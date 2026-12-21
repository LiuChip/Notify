package com.example.qqaihelper.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SubtaskProposalParserTest {
    @Test fun acceptsOnlyBoundedDistinctTitleArrays() {
        assertEquals(listOf("准备材料", "填写申请"), SubtaskProposalParser.parse(
            "```json\n[\"准备材料\",\"填写申请\"]\n```"
        ))
    }

    @Test fun rejectsModelSuppliedTimesObjectsDuplicatesAndOversize() {
        listOf(
            "[\"same\",\"same\"]",
            "[{\"title\":\"review\",\"due_at\":\"2099-01-01\"}]",
            "[\"only one\"]",
            "not json",
            "[" + (1..13).joinToString(",") { "\"step $it\"" } + "]",
        ).forEach { output ->
            try {
                SubtaskProposalParser.parse(output)
                fail("unsafe proposal should be rejected")
            } catch (_: IllegalArgumentException) {
                // Expected
            }
        }
    }

    @Test fun rejectsProseAroundJsonAndMalformedMarkdownFences() {
        listOf(
            "Suggested steps: [\"prepare\",\"submit\"]",
            "[\"prepare\",\"submit\"] these should work",
            "\u0060\u0060\u0060json [\"prepare\",\"submit\"] \u0060\u0060\u0060",
            "\u0060\u0060\u0060xml\n[\"prepare\",\"submit\"]\n\u0060\u0060\u0060",
            "\u0060\u0060\u0060json\n[\"prepare\",\"submit\"]\n\u0060\u0060\u0060 trailing text",
        ).forEach { output ->
            try {
                SubtaskProposalParser.parse(output)
                fail("only a complete JSON array may become a proposal")
            } catch (_: IllegalArgumentException) {
                // Expected
            }
        }
    }

    @Test fun titleValidationMatchesConfirmationLimits() {
        assertEquals(true, SubtaskProposalParser.isValidTitle("准备材料"))
        assertEquals(true, SubtaskProposalParser.isValidTitle("x".repeat(80)))
        assertEquals(false, SubtaskProposalParser.isValidTitle(""))
        assertEquals(false, SubtaskProposalParser.isValidTitle("x".repeat(81)))
        assertEquals(false, SubtaskProposalParser.isValidTitle("first\nsecond"))
    }
}
