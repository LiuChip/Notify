package com.example.qqaihelper.ai

import com.example.qqaihelper.data.Action
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.InputSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class AnalysisPromptTest {
    @Test fun bothPromptsDemonstrateAParseableDecisionWithVagueTime() {
        for (prompt in listOf(AnalysisPrompt.SYSTEM, AnalysisPrompt.NOTIFICATION_SYSTEM)) {
            val example = prompt.lineSequence().single { it.startsWith("{") }
            val decision = DecisionParser.parse(example)
            assertEquals(Action.CREATE, decision.action)
            assertEquals(ItemType.TASK, decision.type)
            assertTrue(decision.reason.isNotBlank())
            assertNull(decision.dueText)
            assertTrue(!decision.dueRaw.isNullOrBlank())
            assertTrue(prompt.contains("action、confidence、reason 必填"))
        }
    }

    @Test fun fixedTimeMeetingsAndAppointmentsAreSchedulesNotGenericTasks() {
        assertTrue(AnalysisPrompt.SYSTEM.contains("会议、预约、上课"))
        assertTrue(AnalysisPrompt.SYSTEM.contains("type 为 schedule"))
    }

    @Test fun explicitDateTimeMustBeNormalizedWithCurrentTimezoneContext() {
        assertTrue(AnalysisPrompt.SYSTEM.contains("换算为 UTC ISO-8601"))
        assertTrue(AnalysisPrompt.SYSTEM.contains("due_raw 保留用户原文中的时间词"))
        assertTrue(AnalysisPrompt.SYSTEM.contains("无法可靠换算时 due_text 必须为 null"))
    }


    @Test fun conversationAnalysisExplicitlyRejectsExamplesAndDateRollover() {
        val request = AnalysisRequest(InputSource.TEXT, "12月14日晚上5点开会", null, null, null)
        val prompt = AnalysisPrompt.user(
            request, emptyList(), emptyList(), null,
            java.time.Instant.parse("2026-12-15T09:00:00Z").toEpochMilli(), conversation = true
        )

        assertTrue(prompt.contains("时区："))
        assertTrue(prompt.contains("已过的日期顺延到明年"))
        assertTrue(prompt.contains(request.rawContent))
    }

    @Test fun notificationKeepsItsOwnDuplicateAndAmbiguityRules() {
        val prompt = AnalysisPrompt.NOTIFICATION_SYSTEM
        assertTrue(prompt.contains("重复通知用 ignore"))
        assertTrue(prompt.contains("低于 0.7"))
        assertFalse(prompt.contains("降级为 create"))
    }
}
