package com.example.qqaihelper.ai

import com.example.qqaihelper.data.Action
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.ItemType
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
            val decision = if (prompt == AnalysisPrompt.NOTIFICATION_SYSTEM) DecisionBatchParser.parse(example).single()
                else DecisionParser.parse(example)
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


    @Test fun reviewedExamRangeRetainsTheEndTimeAndRoom() {
        val line = "算法考试 2030-01-03 14:00-16:00 A301"
        val prompt = AnalysisPrompt.user(AnalysisRequest(InputSource.TEXT, line, null, null, null), emptyList(), emptyList())
        assertTrue(prompt.contains("开始时间"))
        assertTrue(prompt.contains("结束时间"))
        assertTrue(prompt.contains("地点"))
        assertTrue(prompt.endsWith(line))
    }

    @Test fun notificationKeepsItsOwnDuplicateAndAmbiguityRules() {
        val prompt = AnalysisPrompt.NOTIFICATION_SYSTEM
        assertTrue(prompt.contains("重复通知用 ignore"))
        assertTrue(prompt.contains("低于 0.7"))
        assertFalse(prompt.contains("降级为 create"))
    }

    @Test fun notificationDistinguishesItemTargetsAndStructuredChangeSemantics() {
        val prompt = AnalysisPrompt.NOTIFICATION_SYSTEM
        assertTrue(prompt.contains("target_item_id 必须引用条目 id"))
        assertTrue(prompt.contains("target_event_id 仅是容器 id"))
        assertTrue(prompt.contains("change_kind=supplement"))
        assertTrue(prompt.contains("change_kind=replace"))
        assertTrue(prompt.contains("change_kind=reschedule"))
        assertTrue(prompt.contains("change_kind=cancel"))
        assertTrue(prompt.contains("change_kind=add"))
        assertTrue(prompt.contains("普通提及不改变目标"))
    }
}
