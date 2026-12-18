package com.example.qqaihelper.filter

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GenericFilterParserTest {
    @Test
    fun `malformed JSON keeps all original indices`() {
        assertEquals(
            listOf(GenericResult(0, true, ""), GenericResult(1, true, "")),
            GenericFilterParser.parse("{not-json", 2)
        )
    }

    @Test
    fun `partial response preserves original positions and missing items keep`() {
        val parsed = GenericFilterParser.parse(
            """{"results":[{"i":2,"keep":false,"reason":"promotion"},{"i":0,"keep":true,"reason":"event"}]}""",
            4
        )
        assertEquals(
            listOf(
                GenericResult(0, true, "event"),
                GenericResult(1, true, ""),
                GenericResult(2, false, "promotion"),
                GenericResult(3, true, "")
            ),
            parsed
        )
    }

    @Test
    fun `missing invalid and ambiguous results conservatively keep`() {
        val parsed = GenericFilterParser.parse(
            """{"results":[{"i":0,"keep":false},{"i":1,"keep":"false"},{"i":2,"keep":false,"reason":"bad"},{"i":2,"keep":true},{"i":9,"keep":false},null]}""",
            3
        )
        assertEquals(
            listOf(
                GenericResult(0, true, ""),
                GenericResult(1, true, ""),
                GenericResult(2, true, "")
            ),
            parsed
        )
    }

    @Test
    fun `invalid results entry does not discard unrelated valid entries`() {
        assertEquals(
            listOf(GenericResult(0, false, "promotion"), GenericResult(1, true, "")),
            GenericFilterParser.parse(
                """{"results":[{"i":0,"keep":false,"reason":"promotion"},"broken"]}""",
                2
            )
        )
    }

    @Test
    fun `invalid results envelope keeps every item`() {
        assertEquals(
            listOf(GenericResult(0, true, ""), GenericResult(1, true, "")),
            GenericFilterParser.parse("""{"results":{}}""", 2)
        )
    }
}
