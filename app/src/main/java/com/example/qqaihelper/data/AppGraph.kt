package com.example.qqaihelper.data

import android.content.Context
import android.content.pm.ApplicationInfo
import com.example.qqaihelper.AppLogger
import com.example.qqaihelper.agent.ChangeTransactionStore
import com.example.qqaihelper.agent.PackagedPythonRuntime
import com.example.qqaihelper.agent.PipPackages
import com.example.qqaihelper.agent.PythonCreateEventTool
import com.example.qqaihelper.agent.PythonEventReader
import com.example.qqaihelper.agent.PythonItemReader
import com.example.qqaihelper.agent.PythonResult
import com.example.qqaihelper.agent.PythonRunner
import com.example.qqaihelper.agent.PythonStageOperation
import com.example.qqaihelper.agent.PythonBeginTransaction
import com.example.qqaihelper.agent.PythonOrganizerWriter
import com.example.qqaihelper.tools.BuiltInOrganizerScripts
import com.example.qqaihelper.tools.DocumentFormat
import com.example.qqaihelper.tools.DocxDocumentAdapter
import com.example.qqaihelper.tools.DocxPreviewException
import com.example.qqaihelper.tools.DocumentToolUnavailableException
import com.example.qqaihelper.tools.FormatRouter
import com.example.qqaihelper.tools.ToolRecovery
import com.example.qqaihelper.ai.AnalysisCoordinator
import com.example.qqaihelper.ai.DecisionApplier
import com.example.qqaihelper.ai.DeferredLlmClient
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.ai.OpenAiCompatibleClient
import com.example.qqaihelper.reminder.ReminderRecoveryWorker
import com.example.qqaihelper.reminder.ReminderScheduler
import com.example.qqaihelper.tools.BuiltInDocxHealthSample
import com.example.qqaihelper.tools.BuiltInDocumentTools
import com.example.qqaihelper.tools.ToolApprovalRepository
import com.example.qqaihelper.tools.ToolLearningAgent
import com.example.qqaihelper.tools.ToolRepository
import com.example.qqaihelper.tools.RelearnToolAgent
import com.example.qqaihelper.tools.ToolImporter
import com.example.qqaihelper.tools.ThirdPartyToolPolicy
import com.example.qqaihelper.tools.ToolHealthChecker
import com.example.qqaihelper.tools.ToolHealthScheduler
import com.example.qqaihelper.ui.OrganizeController
import com.example.qqaihelper.ui.OrganizeUndoVault
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 应用组合根（plan Task 7 / DESIGN.md:2529-2533 批 0）。
 *
 * 职责：
 *  - 持有 schedule.db 的单一 [ScheduleDbHelper] 与各仓库（后续批次的 UI/分析
 *    都从这里取依赖，不再各自 new helper）；
 *  - [ensureColdStart]：幂等冷启动入口——先跑一次性旧备忘迁移（②），
 *    再登记每日维护任务（④）。必须在 IO 线程调用（内部已切换），
 *    UI 只 await 结果，绝不在主线程读 SQLite；
 *  - 并发安全：互斥 + 已初始化闸门，多个调用方同时触发也只迁移一次。
 *
 * 迁移失败会向上抛出：此时 DB 已被清理（LegacyMemoMigrator 契约），
 * 下次冷启动可重试；调度维护失败只记日志，不阻断启动。
 */
class AppGraph(
    context: Context,
    val clock: Clock = SystemClock
) {
    private val appContext: Context = context.applicationContext
    private val isDebugBuild: Boolean = appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    /** 组合根持有的应用上下文（撤销入口等需要 Context 的组件复用）。 */
    val appContextValue: Context get() = appContext

    /** 单一数据库助手：全应用共享，避免多连接 WAL 竞争。 */
    val helper: ScheduleDbHelper = ScheduleDbHelper(appContext)
    internal val databaseFile: File get() = appContext.getDatabasePath(ScheduleDbHelper.DATABASE_NAME)
    internal fun isoNow(): String = ScheduleTime.iso(clock.now())

    val items: ItemRepository = ItemRepository(helper)
    val events: EventRepository = EventRepository(helper)
    val captureRules: CaptureRuleRepository by lazy { CaptureRuleRepository(appContext, helper) }
    internal val ruleStats = RuleStatsRepository(helper)
    internal val profiles: ProfileRepository = ProfileRepository(helper)
    val drafts: DraftRepository = DraftRepository(helper)
    internal val changeTransactions = ChangeTransactionStore(helper)
    internal val organizer by lazy {
        createOrganizer(DeferredLlmClient { OpenAiCompatibleClient.from(appContext) })
    }

    internal fun createOrganizer(
        model: LlmClient,
        vault: OrganizeUndoVault = OrganizeUndoVault(File(appContext.noBackupFilesDir, "organizer-undo"))
    ): OrganizeController = OrganizeController(
        this, model, vault,
        loadPythonTools = ::loadOrganizerPythonTools,
        loadWriters = ::loadOrganizerWriters
    )

    internal val packagedPythonRuntime by lazy {
        PackagedPythonRuntime(
            appContext.applicationInfo.nativeLibraryDir?.let(::File),
            File(appContext.noBackupFilesDir, "python-runtime"),
            appContext.assets::open
        )
    }

    internal val pipPackages by lazy { PipPackages(appContext, packagedPythonRuntime) }

    /** Test-only observation seam: production always uses the selected packaged script. */
    internal var documentRuntimeOpenerForTests: ((File) -> PythonRunner?)? = null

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
        previewRoot: File = File(appContext.cacheDir, "document-previews")
    ): DocxDocumentAdapter = documentAdapter(format.extension, format, previewRoot)

    internal suspend fun documentAdapter(
        extension: String,
        format: DocumentFormat = DocumentFormat.DOCX,
        previewRoot: File = File(appContext.cacheDir, "document-previews"),
        selectedToolId: Long? = null,
        chatGuard: (() -> Unit)? = null,
    ): DocxDocumentAdapter = withContext(Dispatchers.IO) {
        DocumentFormat.forExtension(extension)?.let(builtInDocumentTools::ensure)
        val thirdPartyEnabled = thirdPartyToolPolicy.isEnabled()
        val tool = if (selectedToolId != null) {
            toolRepository.get(selectedToolId)?.takeIf {
                (if (it.builtin) chatGuard != null else thirdPartyEnabled) && it.status == ToolRepository.STATUS_NORMAL && extension in it.extensions
            } ?: throw DocumentToolUnavailableException(extension)
        } else {
            FormatRouter(
                toolRepository,
                includeBuiltins = true,
                includeThirdParty = thirdPartyEnabled,
            ).route(extension) ?: throw DocumentToolUnavailableException(extension)
        }
        val script = File(tool.scriptPath)
        val processStartGuard: ((() -> Process) -> Process)? = if (tool.builtin) null else { start ->
            if (toolRepository.get(tool.id)?.status != ToolRepository.STATUS_NORMAL) {
                throw DocumentToolUnavailableException(extension)
            }
            thirdPartyToolPolicy.startIfEnabled(extension) {
                toolRepository.startIfNormal(tool.id, extension, start)
            }
        }
        val guardedStart: ((() -> Process) -> Process)? = if (chatGuard == null) processStartGuard else { start ->
            val checked = { chatGuard(); start() }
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
            recovery = if (tool.builtin) null else ToolRecovery(toolRepository),
            ensureExecutionAllowed = {
                chatGuard?.invoke()
                if (!tool.builtin && (!thirdPartyToolPolicy.isEnabled() ||
                        toolRepository.get(tool.id)?.status != ToolRepository.STATUS_NORMAL)) {
                    throw DocumentToolUnavailableException(extension)
                }
            },
        )
    }

    internal suspend fun loadOrganizerTransactions(): PythonBeginTransaction? = withContext(Dispatchers.IO) {
        val scripts = BuiltInOrganizerScripts(
            File(appContext.noBackupFilesDir, "organizer-scripts"), appContext.assets
        ).install().associateBy(File::getName)
        val runner = packagedPythonRuntime.open(scripts.values)
        runner?.let {
            PythonBeginTransaction(
                scripts.getValue("organize_begin_transaction.py"),
                scripts.getValue("organize_rollback_transaction.py"), it
            )
        }
    }

    private fun loadOrganizerWriters(): OrganizeController.Writers? {
        val scripts = BuiltInOrganizerScripts(
            File(appContext.noBackupFilesDir, "organizer-scripts"), appContext.assets
        ).install().associateBy(File::getName)
        val commit = scripts.getValue("organize_commit.py")
        val undo = scripts.getValue("organize_undo.py")
        val runner = packagedPythonRuntime.open(listOf(commit, undo)) ?: return null
        val requests = File(appContext.cacheDir, "organizer-requests")
        return OrganizeController.Writers(
            PythonOrganizerWriter(commit, requests, runner),
            PythonOrganizerWriter(undo, requests, runner)
        )
    }

    private fun loadOrganizerPythonTools(): OrganizeController.PythonTools? {
        val scripts = BuiltInOrganizerScripts(
            File(appContext.noBackupFilesDir, "organizer-scripts"), appContext.assets
        ).install().associateBy(File::getName)
        val reads = listOf("organize_list_events.py", "organize_list_items.py",
            "organize_effective_items.py", "organize_similar_items.py").map(scripts::getValue)
        val runner = packagedPythonRuntime.open(scripts.values, largeReadScripts = reads) ?: return null
        val database = appContext.getDatabasePath(ScheduleDbHelper.DATABASE_NAME)
        return OrganizeController.PythonTools(
            PythonCreateEventTool(scripts.getValue("organize_create_event.py"), runner),
            PythonEventReader(scripts.getValue("organize_list_events.py"), database, runner),
            PythonItemReader(
                scripts.getValue("organize_list_items.py"),
                scripts.getValue("organize_effective_items.py"), database, runner,
                scripts.getValue("organize_similar_items.py")
            ),
            PythonStageOperation(scripts.getValue("organize_stage_operation.py"), runner)
        )
    }

    /** 延迟到第一次分析才读取 AI 配置，冷启动和无配置测试不触网。 */
    val analysisCoordinator: AnalysisCoordinator by lazy {
        AnalysisCoordinator(
            items, profiles,
            // 从组合根构造 ViewModel 时不触发配置解析：未配置 API 的
            // 新装机也能打开录入页，错误推迟到真正点「分析」时才呈现。
            DeferredLlmClient { OpenAiCompatibleClient.from(appContext) },
            clock
        )
    }
    val decisionApplier: DecisionApplier by lazy {
        val scheduler = ReminderScheduler(appContext)
        DecisionApplier(
            itemRepository = items,
            eventRepository = events,
            draftRepository = drafts,
            helper = helper,
            clock = clock,
            reminderSync = { item -> scheduler.sync(item) }
        )
    }

    private class NotificationWork(
        val request: AnalysisRequest,
        val coordinator: AnalysisCoordinator,
        val beforeAttempt: suspend (Int) -> Boolean,
        val maxAttempts: Int,
        val owner: Job
    ) {
        val queuedAt = System.nanoTime()
        val result = CompletableDeferred<List<Long>>()
        val lifetime = Job(owner)
    }

    private fun newNotificationWork(
        request: AnalysisRequest,
        owner: Job,
        coordinator: AnalysisCoordinator,
        maxAttempts: Int,
        beforeAttempt: suspend (Int) -> Boolean
    ): NotificationWork = NotificationWork(
        request = request,
        coordinator = coordinator,
        beforeAttempt = beforeAttempt,
        maxAttempts = maxAttempts,
        owner = owner
    ).also { work ->
        work.lifetime.invokeOnCompletion { if (work.lifetime.isCancelled) work.result.cancel() }
    }

    private val notificationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val notifications = Channel<NotificationWork>(capacity = 64, onUndeliveredElement = {
        it.result.cancel()
        it.lifetime.complete()
    })
    private val notificationWorker by lazy {
        notificationScope.launch {
            for (work in notifications) {
                try {
                    if (!work.result.isActive) continue
                    AppLogger.d("Notification queue wait: ${(System.nanoTime() - work.queuedAt) / 1_000_000} ms")
                    supervisorScope {
                        val task = async(start = CoroutineStart.LAZY) { processNotification(work) }
                        val cancelTask = work.result.invokeOnCompletion { if (work.result.isCancelled) task.cancel() }
                        try {
                            work.result.complete(task.await())
                        } finally {
                            cancelTask.dispose()
                        }
                    }
                } catch (e: CancellationException) {
                    work.result.cancel(e)
                    currentCoroutineContext().ensureActive()
                } catch (e: Exception) {
                    if (work.result.completeExceptionally(e)) {
                        AppLogger.e("Notification processing failed: ${safeFailureType(e)}")
                    }
                } finally {
                    work.lifetime.complete()
                }
            }
        }
    }

    /** Enqueue directly after filtering; suspends for capacity, not for model/commit completion. */
    internal suspend fun enqueueNotification(
        request: AnalysisRequest,
        owner: Job,
        coordinator: AnalysisCoordinator = analysisCoordinator,
        maxAttempts: Int = 1,
        beforeAttempt: suspend (Int) -> Boolean = { true }
    ): kotlinx.coroutines.Deferred<List<Long>> {
        require(request.source == InputSource.NOTIFICATION && maxAttempts >= 1)
        currentCoroutineContext().ensureActive()
        val work = newNotificationWork(request, owner, coordinator, maxAttempts, beforeAttempt)
        try {
            notificationWorker.start()
            notifications.send(work)
        } catch (e: Exception) {
            work.result.cancel()
            work.lifetime.complete()
            throw e
        }
        return work.result
    }

    /**
     * Non-suspending webhook admission into the same FIFO. Returns null when
     * the bounded queue is full or already closed; callers must return 503 and
     * may retry without reserving a deduplication key.
     */
    internal fun tryEnqueueNotification(
        request: AnalysisRequest,
        owner: Job,
        coordinator: AnalysisCoordinator = analysisCoordinator,
        maxAttempts: Int = 1,
        beforeAttempt: suspend (Int) -> Boolean = { true }
    ): kotlinx.coroutines.Deferred<List<Long>>? {
        require(request.source == InputSource.NOTIFICATION && maxAttempts >= 1)
        if (!owner.isActive) return null
        val work = newNotificationWork(request, owner, coordinator, maxAttempts, beforeAttempt)
        notificationWorker.start()
        val result = notifications.trySend(work)
        if (result.isSuccess) return work.result
        work.result.cancel()
        work.lifetime.complete()
        return null
    }

    internal suspend fun analyzeNotification(
        request: AnalysisRequest,
        coordinator: AnalysisCoordinator = analysisCoordinator
    ): List<Long> = enqueueNotification(request, checkNotNull(currentCoroutineContext()[Job]), coordinator).await()

    private suspend fun processNotification(work: NotificationWork): List<Long> {
        val exposures = mutableListOf<List<Long>>()
        val execution = currentCoroutineContext()
        fun ensureActive() {
            work.owner.ensureActive()
            execution.ensureActive()
            work.result.ensureActive()
        }
        fun readContext(now: Long) = work.coordinator.notificationContext(work.request, events, now)
        var committed = false

        try {
            for (allowReplan in listOf(true, false)) {
                val analysis = planNotification(work, exposures, ::ensureActive, ::readContext) ?: return emptyList()
                ensureActive()
                // No failure retry surrounds application or any post-commit work.
                val result = decisionApplier.applyQueuedNotification(
                    work.request, analysis, allowReplan, ::ensureActive, ::readContext
                ) ?: continue
                committed = true
                AppLogger.d("统一分析完成：items=${result.itemIds.size}, draft=${result.draftId}")
                return result.itemIds
            }
            error("Final notification attempt must apply or draft")
        } finally {
            // Exposure can affect profile order. Account after all guards, but discard statistics
            // for work canceled before commit; a committed notification keeps its accounting.
            if (committed || (execution[Job]?.isActive == true && work.owner.isActive && work.result.isActive)) {
                exposures.forEach(work.coordinator::recordExposure)
            }
        }
    }

    private suspend fun planNotification(
        work: NotificationWork,
        exposures: MutableList<List<Long>>,
        ensureActive: () -> Unit,
        readContext: (Long) -> AnalysisCoordinator.NotificationContext
    ): AnalysisCoordinator.NotificationAttempt? {
        for (attempt in 1..work.maxAttempts) {
            ensureActive()
            if (!work.beforeAttempt(attempt)) return null
            ensureActive()
            try {
                // Capture one consistent read snapshot; release it before the model call.
                val db = helper.readableDatabase
                val context = db.inTransaction {
                    ensureActive()
                    readContext(clock.now())
                }
                ensureActive()
                return work.coordinator.analyzeNotification(context) { exposures.add(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("第 $attempt 次统一分析失败: ${e.javaClass.simpleName}")
                if (attempt == work.maxAttempts) throw e
            }
        }
        error("Unreachable notification failure-retry state")
    }

    private val privateTools = File(appContext.noBackupFilesDir, "tools")
    internal val toolRepository = ToolRepository(helper, privateTools)
    internal val toolApprovalRepository by lazy { ToolApprovalRepository(toolRepository) }
    internal var toolLearningLlmClientForTests: LlmClient? = null
    internal val toolLearningAgent by lazy {
        ToolLearningAgent(
            toolRepository,
            toolLearningLlmClientForTests ?: DeferredLlmClient { OpenAiCompatibleClient.from(appContext) },
            thirdPartyToolPolicy::isEnabled,
        )
    }
    internal var relearnLlmClientForTests: LlmClient? = null
    internal val relearnToolAgent by lazy {
        RelearnToolAgent(
            toolRepository,
            privateTools,
            relearnLlmClientForTests ?: DeferredLlmClient { OpenAiCompatibleClient.from(appContext) },
            thirdPartyToolPolicy::isEnabled,
        )
    }
    internal val thirdPartyToolPolicy by lazy { ThirdPartyToolPolicy(appContext) }
    internal val toolImporter by lazy {
        ToolImporter(
            policy = thirdPartyToolPolicy,
            repository = toolRepository,
            stagingDirectory = File(appContext.cacheDir, "third-party-tool-import"),
            openUri = appContext.contentResolver::openInputStream,
        )
    }
    private val builtInDocumentTools by lazy { BuiltInDocumentTools(appContext.assets, toolRepository) }
    /** Register bundled formats before the first tool-page visit, not just after a chat has used them. */
    internal fun ensureDocumentCatalog() {
        val nativeDir = appContext.applicationInfo.nativeLibraryDir ?: return
        if (File(nativeDir, "libpython3.so").canExecute()) {
            DocumentFormat.entries.forEach(builtInDocumentTools::ensure)
        }
    }
    private val docxHealthSample by lazy { BuiltInDocxHealthSample.install(appContext.assets, privateTools, toolRepository) }

    private val toolHealthMutex = Mutex()

    internal suspend fun checkBuiltInToolHealth(): Map<Long, ToolHealthChecker.Status> = toolHealthMutex.withLock {
        withContext(Dispatchers.IO) {
            val script = if (!isDebugBuild) return@withContext emptyMap() else try {
                docxHealthSample
            } catch (_: java.io.IOException) {
                null
            }
            ToolHealthChecker(toolRepository).checkStoredSamples { tool, sample ->
                if (script == null || tool.scriptPath != script.path ||
                    sample != File(script.parentFile, "docx_health_sample.docx") || script.canonicalFile != script
                ) return@checkStoredSamples PythonResult.Unavailable
                try {
                    if (appContext.applicationInfo.nativeLibraryDir.isNullOrEmpty()) {
                        return@checkStoredSamples PythonResult.Unavailable
                    }
                    val runner = packagedPythonRuntime.open(listOf(script))
                        ?: return@checkStoredSamples PythonResult.Unavailable
                    BuiltInDocxHealthSample.run(appContext.cacheDir, script, sample, runner)
                } catch (_: java.io.IOException) {
                    PythonResult.Unavailable
                }
            }
        }
    }

    private val coldStartMutex = Mutex()
    private val coldStartDone = AtomicBoolean(false)

    /**
     * 幂等冷启动：旧 memo 一次性迁移 + 每日维护调度。
     * 返回迁移结果；已初始化过则返回空结果，绝不重复导入。
     */
    suspend fun ensureColdStart(): LegacyMemoMigrator.MigrationResult =
        coldStartMutex.withLock {
            if (coldStartDone.get()) {
                return@withLock LegacyMemoMigrator.MigrationResult(0, emptyList())
            }
            val migration = withContext(Dispatchers.IO) {
                LegacyMemoMigrator(appContext, helper, clock).migrateIfNeeded().also {
                    changeTransactions.recoverInterruptedProposals()
                }
            }
            if (migration.count > 0) {
                AppLogger.d("冷启动迁移旧备忘 ${migration.count} 条")
            }
            try {
                MaintenanceScheduler.schedule(appContext)
            } catch (error: Exception) {
                // 调度失败不阻断启动：WorkManager 会随下次冷启动重试。
                AppLogger.e("每日维护调度失败: ${error.message}")
            }
            if (isDebugBuild) {
                try {
                    withContext(Dispatchers.IO) { docxHealthSample }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    AppLogger.e("Tool health sample installation failed: ${error.javaClass.simpleName}")
                }
                try {
                    ToolHealthScheduler.schedule(appContext)
                } catch (error: Exception) {
                    AppLogger.e("Tool health scheduling failed: ${error.javaClass.simpleName}")
                }
            }
            try {
                withContext(Dispatchers.IO) { ReminderRecoveryWorker.enqueueIfPending(appContext, helper) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLogger.e("还原后提醒恢复调度失败: ${error.javaClass.simpleName}")
            }
            coldStartDone.set(true)
            migration
        }

    /** 仅用于测试清理；生产进程存活期间 helper 常驻。 */
    fun close() {
        notificationScope.cancel()
        notifications.cancel()
        helper.close()
    }

    private fun safeFailureType(error: Throwable): String =
        error.javaClass.simpleName.takeIf { it.matches(Regex("[A-Za-z0-9_$]{1,64}")) } ?: "UnknownException"

    /** 生产时钟。 */
    object SystemClock : Clock {
        override fun now(): Long = System.currentTimeMillis()
    }
}
