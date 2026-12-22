package com.example.qqaihelper.ai

import com.example.qqaihelper.data.Action
import com.example.qqaihelper.data.ItemType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DecisionBatchParserTest {
    @Test
    fun acceptsEmptyAndMultipleCandidatesIncludingAnInclusiveWindow() {
        val start = "2027-03-12T00:00:00.000Z"
        val end = "2027-03-14T23:59:59.999Z"
        val parsed = DecisionBatchParser.parse(
            """{"decisions":[
                {"action":"create","confidence":0.92,"reason":"appointment","title":"Review","type":"schedule","due_text":"$end","start_at":"$start"},
                {"action":"create","confidence":0.91,"reason":"task","title":"Send notes","type":"task"}
            ]}"""
        )

        assertEquals(2, parsed.size)
        assertEquals(start, parsed[0].windowStart)
        assertEquals(end, parsed[0].dueText)
        assertEquals(ItemType.SCHEDULE, parsed[0].type)
        assertEquals("Send notes", parsed[1].title)
        assertEquals(Action.CREATE, parsed[1].action)
        assertTrue(DecisionBatchParser.parse("[]").isEmpty())
    }

    @Test
    fun invalidOrUnsupportedWindowBecomesAnExplicitConfirmationProposal() {
        val end = "2027-03-14T23:59:59.999Z"
        val parsed = DecisionBatchParser.parse(
            """[{"action":"create","confidence":0.95,"reason":"window","title":"Trip","type":"schedule","due_text":"$end","start_at":"2027-03-15T00:00:00.000Z"}]"""
        ).single()

        assertEquals(0.69, parsed.confidence, 0.0)
        assertNull(parsed.windowStart)
        assertNull(parsed.dueText)
        assertTrue(parsed.reason.contains("时段不明确"))
    }

    @Test
    fun rejectsMoreThanThirtyTwoCandidates() {
        val candidate = """{"action":"ignore","confidence":1,"reason":"irrelevant"}"""
        val raw = List(33) { candidate }.joinToString(prefix = "[", postfix = "]")

        try {
            DecisionBatchParser.parse(raw)
            throw AssertionError("A 33-candidate response must be rejected")
        } catch (expected: DecisionParseException) {
            assertTrue(expected.message.orEmpty().contains("32"))
        }
    }
}
