package com.example.qqaihelper.data

import android.content.Context
import com.example.qqaihelper.agent.AgentRunStore
import com.example.qqaihelper.agent.AgentTranscriptStore
import com.example.qqaihelper.agent.ChangeTransactionStore

/** Small dependency scopes owned by the application composition root. */
class CoreGraph internal constructor(
    val context: Context,
    val clock: Clock,
)

/** SQLite-backed application data. One instance owns the only schedule database helper. */
class DataGraph internal constructor(
    context: Context,
    helperOverride: ScheduleDbHelper? = null,
) {
    val helper: ScheduleDbHelper = helperOverride ?: ScheduleDbHelper(context.applicationContext)
    val items = ItemRepository(helper)
    val recycleBin = RecycleBinRepository(items)
    val events = EventRepository(helper)
    val captureRules: CaptureRuleRepository by lazy { CaptureRuleRepository(context.applicationContext, helper) }
    internal val ruleStats = RuleStatsRepository(helper)
    val profiles = ProfileRepository(helper)
    val drafts = DraftRepository(helper)
    internal val modelUsage = ModelUsageStore(helper)
}

/** Durable Agent state is grouped independently from the UI and provider clients. */
class AgentGraph internal constructor(
    val runs: AgentRunStore,
    val transcript: AgentTranscriptStore,
    val transactions: ChangeTransactionStore,
) {
    internal constructor(data: DataGraph) : this(
        AgentRunStore(data.helper),
        AgentTranscriptStore(data.helper),
        ChangeTransactionStore(data.helper),
    )
}

fun AppGraph.coreGraph() = coreGraphOwner
fun AppGraph.dataGraph() = dataGraphOwner
fun AppGraph.agentGraph() = agentGraphOwner
fun AppGraph.toolGraph() = toolGraphOwner
