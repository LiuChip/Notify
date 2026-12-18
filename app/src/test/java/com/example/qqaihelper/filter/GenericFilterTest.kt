package com.example.qqaihelper.filter

import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.ai.LlmException
import com.example.qqaihelper.data.CaptureRule
import com.example.qqaihelper.data.KeywordMode
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GenericFilterTest {
    private val rule = CaptureRule("example.chat", true, emptyList(), KeywordMode.OR, true, "Keep appointments")
    private val messages = listOf("Sale", "Appointment", "Unanswered").map {
        CapturedNotification("Chat", "Sender", it, java.time.LocalDate.of(2026, 12, 6))
    }

    @Test fun partialReplyDropsOnlyTheExplicitlyRejectedMessage() = runBlocking {
        val filter = GenericFilter(client { _, user, timeout ->
            assertEquals(120_000L, timeout)
            val body = JSONObject(user)
            assertEquals("Keep appointments", body.getString("rule"))
            val entries = body.getJSONArray("messages")
            assertEquals(messages.map { it.message }, messages.indices.map { entries.getJSONObject(it).getString("content") })
            """{"results":[{"i":1,"keep":true,"reason":"appointment"},{"i":0,"keep":false,"reason":"promotion"}]}"""
        })
        assertEquals(listOf(false, true, true), filter.filter(rule, messages).map { it.keep })
    }

    @Test fun firstContentTimeoutKeepsTheWholeBatch() = runBlocking {
        val filter = GenericFilter(client { _, _, _ -> throw LlmException("first content timeout") })
        assertEquals(listOf(true, true, true), filter.filter(rule, messages).map { it.keep })
    }

    @Test fun transportFailureKeepsTheWholeBatch() = runBlocking {
        val filter = GenericFilter(client { _, _, _ -> throw LlmException("Connection failed") })
        assertEquals(listOf(true, true, true), filter.filter(rule, messages).map { it.keep })
    }

    @Test fun missingProviderConfigurationKeepsTheWholeBatch() = runBlocking {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val deferred = com.example.qqaihelper.ai.DeferredLlmClient {
            com.example.qqaihelper.ai.OpenAiCompatibleClient.from(context)
        }
        val kept = GenericFilter(deferred).filter(rule, messages)
        assertEquals(messages.indices.toList(), kept.map { it.index })
        assertEquals(listOf(true, true, true), kept.map { it.keep })
    }

    @Test fun callerCancellationIsNotConvertedToAKeepDecision() = runBlocking {
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val filter = GenericFilter(client { _, _, _ ->
            entered.complete(Unit)
            awaitCancellation()
        })
        var returned = false
        val call = launch {
            filter.filter(rule, messages)
            returned = true
        }
        entered.await()
        call.cancel()
        call.join()
        org.junit.Assert.assertFalse(returned)
    }

    private fun client(reply: suspend (String, String, Long) -> String): LlmClient = object : LlmClient {
        override suspend fun complete(system: String, user: String, timeoutMs: Long): String = reply(system, user, timeoutMs)
    }
}
