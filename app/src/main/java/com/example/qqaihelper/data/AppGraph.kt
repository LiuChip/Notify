package com.example.qqaihelper.data

import android.content.Context
import com.example.qqaihelper.agent.PythonCreateEventTool
import com.example.qqaihelper.agent.PythonEventReader
import com.example.qqaihelper.agent.PythonItemReader
import com.example.qqaihelper.agent.PythonRunner
import com.example.qqaihelper.agent.PythonStageOperation
import com.example.qqaihelper.agent.PythonBeginTransaction
import com.example.qqaihelper.agent.PythonOrganizerWriter
import com.example.qqaihelper.tools.BuiltInOrganizerScripts
import com.example.qqaihelper.tools.DocumentFormat
import com.example.qqaihelper.tools.DocxDocumentAdapter
import com.example.qqaihelper.ai.AnalysisCoordinator
import com.example.qqaihelper.ai.DecisionApplier
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.tools.ToolHealthChecker
import com.example.qqaihelper.ui.OrganizeController
import com.example.qqaihelper.ui.OrganizeUndoVault
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Compatibility facade that composes independent data, Agent, model, tool, notification, and runtime graphs. */
class AppGraph(
    context: Context,
    val clock: Clock = SystemClock
) {
    private val appContext: Context = context.applicationContext

    internal val coreGraphOwner = CoreGraph(appContext, clock)
    internal val dataGraphOwner by lazy { DataGraph(coreGraphOwner.context) }
    internal val agentGraphOwner by lazy { AgentGraph(dataGraphOwner) }
    internal val modelGraphOwner by lazy { ModelGraph(appContext, clock, dataGraphOwner) }

    /** 组合根持有的应用上下文（撤销入口等需要 Context 的组件复用）。 */
    val appContextValue: Context get() = coreGraphOwner.context
    internal val capabilities get() = toolGraphOwner.capabilities

    internal val toolGraphOwner by lazy { ToolGraph(appContext, helper, modelGraphOwner::trackedModelClient) }

    /** Compatibility accessors keep existing consumers on the shared capability owners. */
    val helper: ScheduleDbHelper get() = dataGraphOwner.helper
    internal val databaseFile: File get() = appContext.getDatabasePath(ScheduleDbHelper.DATABASE_NAME)
    internal fun isoNow(): String = ScheduleTime.iso(clock.now())

    val items: ItemRepository get() = dataGraphOwner.items
    val recycleBin: RecycleBinRepository get() = dataGraphOwner.recycleBin
    val events: EventRepository get() = dataGraphOwner.events
    val captureRules: CaptureRuleRepository get() = dataGraphOwner.captureRules
    internal val ruleStats: RuleStatsRepository get() = dataGraphOwner.ruleStats
    internal val profiles: ProfileRepository get() = dataGraphOwner.profiles
    val drafts: DraftRepository get() = dataGraphOwner.drafts
    internal val modelUsage: ModelUsageStore get() = dataGraphOwner.modelUsage
    internal val agentRuns get() = agentGraphOwner.runs
    internal val agentTranscripts get() = agentGraphOwner.transcript
    internal val changeTransactions get() = agentGraphOwner.transactions
    internal fun modelUsageReporter() = modelGraphOwner.usageReporter()
    internal fun trackedModelClient(purpose: String): LlmClient = modelGraphOwner.trackedModelClient(purpose)
    val analysisCoordinator: AnalysisCoordinator get() = modelGraphOwner.analysisCoordinator
    val decisionApplier: DecisionApplier get() = modelGraphOwner.decisionApplier
    internal val organizer by lazy {
        createOrganizer(trackedModelClient("organizer"))
    }

    internal fun createOrganizer(
        model: LlmClient,
        vault: OrganizeUndoVault = OrganizeUndoVault(File(appContext.noBackupFilesDir, "organizer-undo"))
    ): OrganizeController = OrganizeController(
        this, model, vault,
        loadPythonTools = ::loadOrganizerPythonTools,
        loadWriters = ::loadOrganizerWriters
    )

    internal val packagedPythonRuntime get() = toolGraphOwner.packagedPythonRuntime
    internal val pipPackages get() = toolGraphOwner.pipPackages

    internal var documentRuntimeOpenerForTests: ((File) -> PythonRunner?)?
        get() = toolGraphOwner.documentRuntimeOpenerForTests
        set(value) { toolGraphOwner.documentRuntimeOpenerForTests = value }

    internal suspend fun documentAdapter(
        format: DocumentFormat,
        previewRoot: File = File(appContext.cacheDir, "document-previews")
    ): DocxDocumentAdapter = toolGraphOwner.documentAdapter(format, previewRoot)

    internal suspend fun documentAdapter(
        extension: String,
        format: DocumentFormat = DocumentFormat.DOCX,
        previewRoot: File = File(appContext.cacheDir, "document-previews"),
        selectedToolId: Long? = null,
        chatGuard: (() -> Unit)? = null,
    ): DocxDocumentAdapter = toolGraphOwner.documentAdapter(extension, format, previewRoot, selectedToolId, chatGuard)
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

    private val notificationGraphDelegate = lazy {
        NotificationGraph(clock, helper, events, { analysisCoordinator }, { decisionApplier })
    }
    internal val notificationGraph: NotificationGraph by notificationGraphDelegate
    internal val notificationProcessing get() = notificationGraph.processing

    internal suspend fun enqueueNotification(
        request: AnalysisRequest,
        owner: Job,
        coordinator: AnalysisCoordinator = analysisCoordinator,
        maxAttempts: Int = 1,
        beforeAttempt: suspend (Int) -> Boolean = { true }
    ): kotlinx.coroutines.Deferred<List<Long>> =
        notificationGraph.enqueue(request, owner, coordinator, maxAttempts, beforeAttempt)

    internal suspend fun retryNotification(
        processingId: String,
        owner: Job,
        coordinator: AnalysisCoordinator = analysisCoordinator,
        maxAttempts: Int = 1,
        beforeAttempt: suspend (Int) -> Boolean = { true }
    ): kotlinx.coroutines.Deferred<List<Long>> =
        notificationGraph.retry(processingId, owner, coordinator, maxAttempts, beforeAttempt)

    internal suspend fun analyzeNotification(
        request: AnalysisRequest,
        coordinator: AnalysisCoordinator = analysisCoordinator
    ): List<Long> = notificationGraph.analyze(request, coordinator)
    internal val privateTools get() = toolGraphOwner.privateTools
    internal val toolRepository get() = toolGraphOwner.repository
    internal val toolApprovalRepository get() = toolGraphOwner.approvalRepository
    internal var toolLearningLlmClientForTests: LlmClient?
        get() = toolGraphOwner.learningModelForTests
        set(value) { toolGraphOwner.learningModelForTests = value }
    internal val toolLearningAgent get() = toolGraphOwner.learningAgent
    internal var relearnLlmClientForTests: LlmClient?
        get() = toolGraphOwner.relearnModelForTests
        set(value) { toolGraphOwner.relearnModelForTests = value }
    internal val relearnToolAgent get() = toolGraphOwner.relearnAgent
    internal val thirdPartyToolPolicy get() = toolGraphOwner.thirdPartyPolicy
    internal val toolImporter get() = toolGraphOwner.importer
    internal fun ensureDocumentCatalog() = toolGraphOwner.ensureDocumentCatalog()
    internal suspend fun checkBuiltInToolHealth(): Map<Long, ToolHealthChecker.Status> =
        toolGraphOwner.checkBuiltInToolHealth()
    private val runtimeGraphDelegate = lazy {
        RuntimeGraph(
            appContext,
            clock,
            helper,
            agentRuns,
            modelUsage,
            notificationProcessing,
            changeTransactions,
            toolGraphOwner,
        )
    }
    internal val runtimeGraphOwner: RuntimeGraph by runtimeGraphDelegate

    suspend fun ensureColdStart(): LegacyMemoMigrator.MigrationResult = runtimeGraphOwner.ensureColdStart()
    /** 仅用于测试清理；生产进程存活期间 helper 常驻。 */
    fun close() {
        if (notificationGraphDelegate.isInitialized()) notificationGraph.close()
        helper.close()
    }

    /** 生产时钟。 */
    object SystemClock : Clock {
        override fun now(): Long = System.currentTimeMillis()
    }
}
