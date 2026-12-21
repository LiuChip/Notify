package com.example.qqaihelper.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.data.ScheduleDbHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AgentRunStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val databaseName = "agent-run-store-test.db"
    private val helper = ScheduleDbHelper(context, databaseName)

    @After fun cleanup() {
        helper.close()
        context.deleteDatabase(databaseName)
    }

    @Test fun interruptedRunsAreRecoverableAndSideEffectsAreClaimedOnlyOnce() {
        val runs = AgentRunStore(helper)
        val transcript = AgentTranscriptStore(helper)
        val now = 1_800_000_000_000L
        val runId = runs.start("session-1", now, messageId = 12)
        runs.checkpoint(runId, AgentRunStore.Status.WAITING_MODEL, now + 1, "round=1")
        assertTrue(runs.claimSideEffect(runId, "create_schedule:hash", now + 2))
        assertFalse(runs.claimSideEffect(runId, "create_schedule:hash", now + 3))
        transcript.append(
            runId, 1, AgentTranscriptStore.Kind.TOOL_CALL, "工具调用已记录",
            now = now + 2,
        )

        assertEquals(1, runs.markInterrupted(now + 4))
        assertEquals(12L, runs.listForSession("session-1").single().messageId)
        val recoverable = runs.recoverable("session-1")
        assertNotNull(recoverable)
        assertEquals(AgentRunStore.Status.RECOVERABLE, recoverable?.status)
        assertEquals("process_interrupted", recoverable?.errorKind)
        assertEquals(12L, recoverable?.messageId)
        assertEquals(AgentTranscriptStore.Kind.TOOL_CALL, transcript.list(runId).single().kind)

        assertTrue(runs.acknowledge(runId, now + 5))
        assertNull(runs.recoverable("session-1"))
        assertFalse(runs.acknowledge(runId, now + 6))
    }

    @Test fun expiredApprovalIsMarkedReviewedAndCannotReappearAsRecoverable() {
        val runs = AgentRunStore(helper)
        val now = 1_800_000_000_000L
        val runId = runs.start("session-expiry", now)
        runs.checkpoint(runId, AgentRunStore.Status.WAITING_APPROVAL, now + 1, "waiting_approval")

        // Persisted timestamps have second precision, so test strictly on either side
        // by whole seconds instead of relying on subsecond comparisons.
        assertEquals(0, runs.expirePendingApprovals(now + 24L * 60 * 60_000 - 2_000))
        assertEquals(1, runs.expirePendingApprovals(now + 24L * 60 * 60_000 + 2_000))
        assertEquals(AgentRunStore.Status.REVIEWED, runs.listForSession("session-expiry").single().status)
        assertNull(runs.recoverable("session-expiry"))
    }

    @Test fun discardingInterruptedRunRemovesItsTranscriptAndSideEffectsOnly() {
        val runs = AgentRunStore(helper)
        val transcript = AgentTranscriptStore(helper)
        val now = 1_800_000_000_000L
        val abandoned = runs.start("session-discard", now)
        val retained = runs.start("session-discard", now + 1)
        runs.checkpoint(abandoned, AgentRunStore.Status.EXECUTING_TOOL, now + 2, "tool=create_schedule")
        runs.checkpoint(retained, AgentRunStore.Status.EXECUTING_TOOL, now + 3, "tool=create_schedule")
        assertTrue(runs.claimSideEffect(abandoned, "create_schedule:one", now + 4))
        assertTrue(runs.claimSideEffect(retained, "create_schedule:two", now + 4))
        transcript.append(abandoned, 1, AgentTranscriptStore.Kind.TOOL_CALL, "abandoned", now = now + 5)
        transcript.append(retained, 1, AgentTranscriptStore.Kind.TOOL_CALL, "retained", now = now + 5)
        assertEquals(2, runs.markInterrupted(now + 6))

        assertTrue(runs.discardRecoverable(abandoned))
        assertFalse(runs.discardRecoverable(abandoned))
        val remainingRuns = runs.listForSession("session-discard").map { it.id }
        assertTrue(retained in remainingRuns)
        assertFalse(abandoned in remainingRuns)
        assertTrue(transcript.list(abandoned).isEmpty())
        assertEquals("retained", transcript.list(retained).single().summary)
        val remainingSideEffects = helper.readableDatabase.rawQuery(
            "SELECT run_id FROM agent_side_effect ORDER BY run_id", null,
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        assertEquals(listOf(retained), remainingSideEffects)
    }

    @Test fun terminalCleanupAlsoPurgesUnlinkedSideEffectsAndTranscript() {
        val runs = AgentRunStore(helper)
        val transcript = AgentTranscriptStore(helper)
        val now = 1_800_000_000_000L
        val runId = runs.start("session-cleanup", now)
        runs.checkpoint(runId, AgentRunStore.Status.SUCCEEDED, now, "complete")
        runs.claimSideEffect(runId, "create_schedule:one", now)
        transcript.append(runId, 1, AgentTranscriptStore.Kind.RUN_COMPLETED, "done", now = now)

        assertEquals(1, runs.cleanup(now + 31L * 86_400_000L))
        assertTrue(transcript.list(runId).isEmpty())
        assertEquals(0, helper.readableDatabase.rawQuery("SELECT 1 FROM agent_side_effect", null).use { it.count })
    }
}
