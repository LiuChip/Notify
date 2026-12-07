package com.example.qqaihelper.reminder

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OrganizerReminderRecoveryTest {
    @Test fun failedEnqueueAttemptsRecoveryWithoutRestart() = runBlocking {
        val calls = mutableListOf<String>()
        recoverOrganizerReminders(
            enqueue = { calls += "enqueue"; error("WorkManager storage unavailable") },
            drain = { calls += "drain" }
        )
        assertEquals(listOf("enqueue", "drain"), calls)
    }

    @Test fun acceptedEnqueueDoesNotAlsoDrain() = runBlocking {
        val calls = mutableListOf<String>()
        recoverOrganizerReminders(enqueue = { calls += "enqueue" }, drain = { calls += "drain" })
        assertEquals(listOf("enqueue"), calls)
    }

    @Test fun cancellationIsNotAnEnqueueFailure() = runBlocking {
        val calls = mutableListOf<String>()
        val failure = runCatching {
            recoverOrganizerReminders(enqueue = { throw CancellationException() }, drain = { calls += "drain" })
        }.exceptionOrNull()
        assertEquals(CancellationException::class.java, failure?.javaClass)
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun fallbackFailureDoesNotMaskCommittedOrganizerResult() = runBlocking {
        recoverOrganizerReminders(enqueue = { error("enqueue failure") }, drain = { error("drain failure") })
    }
}
