package com.example.qqaihelper.data

import android.content.Context
import android.content.pm.ApplicationInfo
import com.example.qqaihelper.agent.PackagedPythonRuntime
import com.example.qqaihelper.agent.PipPackages
import com.example.qqaihelper.agent.PythonResult
import com.example.qqaihelper.agent.PythonRunner
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.security.CapabilityPolicy
import com.example.qqaihelper.tools.BuiltInDocxHealthSample
import com.example.qqaihelper.tools.BuiltInDocumentTools
import com.example.qqaihelper.tools.DocxDocumentAdapter
import com.example.qqaihelper.tools.DocxPreviewException
import com.example.qqaihelper.tools.DocumentFormat
import com.example.qqaihelper.tools.DocumentToolUnavailableException
import com.example.qqaihelper.tools.FormatRouter
import com.example.qqaihelper.tools.RelearnToolAgent
import com.example.qqaihelper.tools.ThirdPartyToolPolicy
import com.example.qqaihelper.tools.ToolApprovalRepository
import com.example.qqaihelper.tools.ToolHealthChecker
import com.example.qqaihelper.tools.ToolImporter
import com.example.qqaihelper.tools.ToolLearningAgent
import com.example.qqaihelper.tools.ToolRecovery
import com.example.qqaihelper.tools.ToolRepository
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Owns user and bundled tools plus their guarded Python/document execution paths. */
class ToolGraph internal constructor(
    private val appContext: Context,
    helper: ScheduleDbHelper,
    private val trackedModelClient: (String) -> LlmClient,
) {
    private val isDebugBuild = appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    internal val capabilities by lazy { CapabilityPolicy.android(appContext) }
    internal val privateTools = File(appContext.noBackupFilesDir, "tools")

    val repository = ToolRepository(helper, privateTools)
    val approvalRepository by lazy { ToolApprovalRepository(repository) }
    val thirdPartyPolicy by lazy { ThirdPartyToolPolicy(appContext) }
    val importer by lazy {
        ToolImporter(
            policy = thirdPartyPolicy,
            repository = repository,
            stagingDirectory = File(appContext.cacheDir, "third-party-tool-import"),
            openUri = appContext.contentResolver::openInputStream,
        )
    }
    internal var learningModelForTests: LlmClient? = null
    val learningAgent by lazy {
        ToolLearningAgent(
            repository,
            learningModelForTests ?: trackedModelClient("tool_learning"),
            thirdPartyPolicy::isEnabled,
        )
    }
    internal var relearnModelForTests: LlmClient? = null
    val relearnAgent by lazy {
        RelearnToolAgent(
            repository,
            privateTools,
            relearnModelForTests ?: trackedModelClient("tool_relearn"),
            thirdPartyPolicy::isEnabled,
        )
    }

    internal val packagedPythonRuntime by lazy {
        PackagedPythonRuntime(
            appContext.applicationInfo.nativeLibraryDir?.let(::File),
            File(appContext.noBackupFilesDir, "python-runtime"),
            appContext.assets::open,
        )
    }
    internal val pipPackages by lazy { PipPackages(appContext, packagedPythonRuntime) }

    /** Test-only seam. Production uses the reviewed tool's packaged execution path. */
    internal var documentRuntimeOpenerForTests: ((File) -> PythonRunner?)? = null
    private val builtInDocumentTools by lazy { BuiltInDocumentTools(appContext.assets, repository) }
    private val docxHealthSample by lazy {
        BuiltInDocxHealthSample.install(appContext.assets, privateTools, repository)
    }
    private val toolHealthMutex = Mutex()

    private fun openDocumentRuntime(
        script: File,
        builtin: Boolean,
        processStartGuard: ((() -> Process) -> Process)? = null,
    ): PythonRunner? {
        val testOpener = documentRuntimeOpenerForTests
        return if (testOpener != null) testOpener(script)
        else if (!builtin) pipPackages.openReviewed(script, checkNotNull(processStartGuard))
        else packagedPythonRuntime.open(listOf(script), processStartGuard = processStartGuard)
    }

    internal suspend fun documentAdapter(
        format: DocumentFormat,
        previewRoot: File = File(appContext.cacheDir, "document-previews"),
    ): DocxDocumentAdapter = documentAdapter(format.extension, format, previewRoot)

    internal suspend fun documentAdapter(
        extension: String,
        format: DocumentFormat = DocumentFormat.DOCX,
        previewRoot: File = File(appContext.cacheDir, "document-previews"),
        selectedToolId: Long? = null,
        chatGuard: (() -> Unit)? = null,
    ): DocxDocumentAdapter = withContext(Dispatchers.IO) {
        DocumentFormat.forExtension(extension)?.let(builtInDocumentTools::ensure)
        val thirdPartyEnabled = thirdPartyPolicy.isEnabled()
        val tool = if (selectedToolId != null) {
            repository.get(selectedToolId)?.takeIf {
                (if (it.builtin) chatGuard != null else thirdPartyEnabled) &&
                    it.status == ToolRepository.STATUS_NORMAL && extension in it.extensions
            } ?: throw DocumentToolUnavailableException(extension)
        } else {
            FormatRouter(repository, includeBuiltins = true, includeThirdParty = thirdPartyEnabled)
                .route(extension) ?: throw DocumentToolUnavailableException(extension)
        }
        val script = File(tool.scriptPath)
        fun requireCurrentTool() {
            val live = repository.get(tool.id)
            if (live == null || live.builtin != tool.builtin || live.scriptPath != tool.scriptPath ||
                extension !in live.extensions || !capabilities.documentAllowed(live) { repository.approvalFor(it) != null }) {
                throw DocumentToolUnavailableException(extension)
            }
        }
        requireCurrentTool()
        val processStartGuard: ((() -> Process) -> Process)? = if (tool.builtin) null else { start ->
            if (repository.get(tool.id)?.status != ToolRepository.STATUS_NORMAL) {
                throw DocumentToolUnavailableException(extension)
            }
            thirdPartyPolicy.startIfEnabled(extension) { repository.startIfNormal(tool.id, extension, start) }
        }
        val guardedStart: (() -> Process) -> Process = { start ->
            val checked = { chatGuard?.invoke(); requireCurrentTool(); start() }
            processStartGuard?.invoke(checked) ?: checked()
        }
        val runner = openDocumentRuntime(script, tool.builtin, guardedStart)
            ?: throw DocxPreviewException(DocxPreviewException.Reason.RUNTIME_UNAVAILABLE)
        DocxDocumentAdapter(
            previewRoot = previewRoot,
            script = script,
            runner = runner,
            format = format,
            inputExtension = extension,
            toolId = if (tool.builtin) null else tool.id,
            recovery = if (tool.builtin) null else ToolRecovery(repository),
            ensureExecutionAllowed = { chatGuard?.invoke(); requireCurrentTool() },
        )
    }

    /** Register bundled formats before the first tool-page visit. */
    internal fun ensureDocumentCatalog() {
        val nativeDir = appContext.applicationInfo.nativeLibraryDir ?: return
        if (File(nativeDir, "libpython3.so").canExecute()) {
            DocumentFormat.entries.forEach(builtInDocumentTools::ensure)
        }
    }

    internal fun installDebugHealthSample() {
        docxHealthSample
    }

    internal suspend fun checkBuiltInToolHealth(): Map<Long, ToolHealthChecker.Status> = toolHealthMutex.withLock {
        withContext(Dispatchers.IO) {
            val script = if (!isDebugBuild) return@withContext emptyMap() else try {
                docxHealthSample
            } catch (_: java.io.IOException) {
                null
            }
            ToolHealthChecker(repository).checkStoredSamples { tool, sample ->
                if (script == null || tool.scriptPath != script.path ||
                    sample != File(script.parentFile, "docx_health_sample.docx") || script.canonicalFile != script
                ) return@checkStoredSamples PythonResult.Unavailable
                try {
                    if (appContext.applicationInfo.nativeLibraryDir.isNullOrEmpty()) {
                        return@checkStoredSamples null
                    }
                    val runner = packagedPythonRuntime.open(listOf(script)) ?: return@checkStoredSamples null
                    BuiltInDocxHealthSample.run(appContext.cacheDir, script, sample, runner)
                } catch (_: java.io.IOException) {
                    PythonResult.Unavailable
                }
            }
        }
    }
}
