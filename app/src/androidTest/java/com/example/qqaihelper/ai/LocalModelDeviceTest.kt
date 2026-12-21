package com.example.qqaihelper.ai

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.data.Action
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.localllm.LocalLlmManager
import com.example.qqaihelper.localllm.PluginManager
import com.example.qqaihelper.reminder.ReminderScheduler
import com.example.qqaihelper.tools.DocumentToolUnavailableException
import com.example.qqaihelper.tools.RelearnToolAgent
import com.example.qqaihelper.tools.ToolApprovalRepository
import com.example.qqaihelper.tools.ToolLearningAgent
import com.example.qqaihelper.tools.ToolRepository
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test

/** Real local provider. Pinned QA archive and synthetic inputs only. */
class LocalModelDeviceTest {
    @Test fun localModelPreservesVagueDueAndInfersOneHundredEightyDays() = withLocalModel { graph ->
        val request = AnalysisRequest(InputSource.TEXT, "近期交周报", null, null, null)
        val decision = graph.analysisCoordinator.analyze(request).decision
        assertEquals(decision.toString(), Action.CREATE, decision.action)
        val before = graph.clock.now()
        val result = graph.decisionApplier.apply(request, decision, graph.items.queryEffective(before))
        val item = checkNotNull(result.itemIds.singleOrNull()?.let(graph.items::get)) { decision.toString() }
        assertTrue(decision.toString(), item.dueInferred)
        assertTrue("$decision, stored=${item.dueRaw}", item.dueRaw.orEmpty().contains("近期"))
        assertTrue(decision.toString(), ScheduleTime.epoch(item.due) - TimeUnit.DAYS.toMillis(180) in before..graph.clock.now())
    }

    @Test fun generatedCourseToolRemainsPendingAndCannotStart() = withLocalModel { graph ->
        val context = graph.appContextValue
        val directory = File(context.cacheDir, "qa-proposal-${UUID.randomUUID()}")
        check(directory.mkdir())
        try {
            val repository = ToolRepository(graph.helper, directory)
            val agent = ToolLearningAgent(repository, ModelProvider.from(context)) { true }
            val tool = agent.propose("course", "UTF-8 plain text, one course per line: title, weekday, time").tool
            assertEquals(ToolRepository.STATUS_PENDING, tool.status)
            assertEquals(listOf("course"), tool.extensions)
            val review = ToolApprovalRepository(repository).review(tool.id)
            assertTrue(review.source.isNotBlank())
            val failure = runCatching { repository.startIfNormal(tool.id, "course") { error("unexpected start") } }
            assertTrue(failure.exceptionOrNull() is DocumentToolUnavailableException)
        } finally {
            check(directory.deleteRecursively())
        }
    }

    @Test fun relearningKeepsOriginalAndRequiresFreshApproval() = withLocalModel { graph ->
        val context = graph.appContextValue
        val directory = File(context.cacheDir, "qa-relearn-${UUID.randomUUID()}")
        check(directory.mkdir())
        try {
            val repository = ToolRepository(graph.helper, directory)
            val original = "print('fixture')"
            val old = repository.create("QA predecessor", listOf("course"), "Fixture", original, false)
            val reviews = ToolApprovalRepository(repository)
            val fixture = reviews.review(old.id)
            assertEquals(original, fixture.source)
            reviews.approve(fixture, "fixed fixture")
            repository.setStatus(old.id, ToolRepository.STATUS_STALE)
            val agent = RelearnToolAgent(repository, directory, ModelProvider.from(context)) { true }
            val proposal = agent.relearn(old.id, RelearnToolAgent.FailureReason.SAMPLE_MISMATCH)
            val tool = proposal.pendingTool
            assertEquals(old.id, tool.predecessorId)
            assertEquals(ToolRepository.STATUS_PENDING, tool.status)
            assertTrue(repository.reviewReplacement(tool.id).source.isNotBlank())
            assertEquals(original, File(old.scriptPath).readText())
            assertEquals(ToolRepository.STATUS_STALE, repository.get(old.id)?.status)
        } finally {
            check(directory.deleteRecursively())
        }
    }

    companion object {
        private const val MODEL_ID = "qwen2.5-1.5b-mnn"
        private const val MODEL_DIGEST = "0a1d3074acf5b6437d046b5f03cd57aeac6cad4cb16f09a0068a57ab62a2960a"
        private var installedFixture: File? = null

        // Verify and expand the 880 MB archive once. Each test still loads its own inference instance.
        @JvmStatic @BeforeClass fun installFixture() {
            if (InstrumentationRegistry.getArguments().getString("localModel") != "true") return
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName == "com.github.liuchip.notify.automation")
            val directory = File(PluginManager.pluginsRoot(context), MODEL_ID)
            check(!directory.exists()) { "Refusing to replace installed model" }
            val zip = File(context.filesDir, "qa-fixtures/qa-qwen15.zip")
            val hash = MessageDigest.getInstance("SHA-256")
            zip.inputStream().use { input ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    hash.update(buffer, 0, count)
                }
            }
            assertEquals(MODEL_DIGEST, hash.digest().joinToString("") { "%02x".format(it) })
            val plugin = zip.inputStream().buffered(128 * 1024).use {
                PluginManager.installFromZip(context, it, zip.length())
            }
            assertEquals(MODEL_ID, plugin?.id)
            installedFixture = directory
        }

        @JvmStatic @AfterClass fun removeFixture() {
            installedFixture?.let { check(it.deleteRecursively()) }
            installedFixture = null
        }
    }

    private fun withLocalModel(test: suspend (AppGraph) -> Unit) = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("localModel") == "true")
        check(installedFixture?.isDirectory == true)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.all[AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED] as Boolean?
        val selected = prefs.getString(PluginManager.KEY_CURRENT_PLUGIN, null)
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        val graph = HomeActivity.graphFor(context)
        try {
            PluginManager.setCurrent(context, MODEL_ID)
            prefs.edit().putBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, true).commit()
            test(graph)
        } finally {
            LocalLlmManager.stopServer()
            LocalLlmManager.unload()
            PluginManager.setCurrent(context, selected)
            prefs.edit().apply {
                if (enabled == null) remove(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED)
                else putBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, enabled)
            }.commit()
            graph.items.queryEffective(graph.clock.now()).forEach { ReminderScheduler(context).cancel(it.id) }
            HomeActivity.resetGraphForTests()
            context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        }
    }
}
