package com.example.qqaihelper.agent

import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class PythonItemReaderTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun effectiveRowsPreserveRecurrenceFieldsAndOriginalDue() = runBlocking {
        val database = folder.newFile("schedule.db")
        val script = folder.newFile("organize_effective_items.py")
        val runner = object : PythonRunner {
            override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult =
                PythonResult.Completed(0, """{"ok":true,"items":[{"id":2,"title":"Repeating","event_id":1,"due":"2026-12-06T23:59:59.999Z","next_occurrence":"2026-12-07T00:00:00.000Z","rrule":"FREQ=DAILY","type":"SCHEDULE","done":false}]}""", "")
        }
        val reader = PythonItemReader(script, script, database, runner)

        val reply = reader.queryEffective(1L)

        val item = reply.getJSONArray("items").getJSONObject(0)
        assertEquals("2026-12-06T23:59:59.999Z", item.getString("due"))
        assertEquals("2026-12-07T00:00:00.000Z", item.getString("next_occurrence"))
        assertEquals("FREQ=DAILY", item.getString("rrule"))
    }
}
