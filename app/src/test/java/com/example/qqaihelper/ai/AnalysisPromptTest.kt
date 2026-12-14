package com.example.qqaihelper.ai

import com.example.qqaihelper.data.Action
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
            val decision = DecisionParser.parse(example)
            assertEquals(Action.CREATE, decision.action)
            assertEquals(ItemType.TASK, decision.type)
            assertTrue(decision.reason.isNotBlank())
            assertNull(decision.dueText)
            assertTrue(!decision.dueRaw.isNullOrBlank())
            assertTrue(prompt.contains("action、confidence、reason 必填"))
        }
    }

    @Test fun notificationKeepsItsOwnDuplicateAndAmbiguityRules() {
        val prompt = AnalysisPrompt.NOTIFICATION_SYSTEM
        assertTrue(prompt.contains("重复通知用 ignore"))
        assertTrue(prompt.contains("低于 0.7"))
        assertFalse(prompt.contains("降级为 create"))
    }
}
