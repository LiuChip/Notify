package com.example.qqaihelper.tools

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ThirdPartyToolPolicyTest {
    @Test
    fun disablingWaitsForAnAdmittedProcessStartAndRejectsLaterStarts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("third_party_tool_policy", Context.MODE_PRIVATE).edit().clear().commit()
        val policy = ThirdPartyToolPolicy(context).apply { enableAfterAcknowledgement() }
        val executor = Executors.newFixedThreadPool(2)
        val startEntered = CountDownLatch(1)
        val releaseStart = CountDownLatch(1)
        val attemptingDisable = CountDownLatch(1)
        val disableFinished = CountDownLatch(1)
        try {
            val processStart = executor.submit<String> {
                policy.startIfEnabled("docx") {
                    startEntered.countDown()
                    check(releaseStart.await(2, TimeUnit.SECONDS))
                    "started"
                }
            }
            assertTrue(startEntered.await(2, TimeUnit.SECONDS))
            executor.submit { attemptingDisable.countDown(); policy.disable(); disableFinished.countDown() }
            assertTrue(attemptingDisable.await(2, TimeUnit.SECONDS))
            assertFalse("disable must serialize behind an admitted process start", disableFinished.await(50, TimeUnit.MILLISECONDS))
            releaseStart.countDown()
            assertEquals("started", processStart.get(2, TimeUnit.SECONDS))
            assertTrue(disableFinished.await(2, TimeUnit.SECONDS))
            assertFalse(policy.isEnabled())
            assertThrows(DocumentToolUnavailableException::class.java) {
                policy.startIfEnabled("docx") { "must not start" }
            }
        } finally {
            releaseStart.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun importsAreDisabledUntilTheCurrentRiskWarningIsAccepted() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("third_party_tool_policy", Context.MODE_PRIVATE).edit().clear().commit()

        val policy = ThirdPartyToolPolicy(context)
        assertFalse(policy.isEnabled())
        assertTrue(policy.requiresEnableWarning())

        policy.enableAfterAcknowledgement()
        assertTrue(policy.isEnabled())
        assertFalse(policy.requiresEnableWarning())
        assertTrue(ThirdPartyToolPolicy(context).isEnabled())

        policy.disable()
        assertFalse(ThirdPartyToolPolicy(context).isEnabled())
    }
}
