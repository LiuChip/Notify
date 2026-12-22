package com.example.qqaihelper

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DiagnosticTextTest {
    @Test fun logsAndExportNeverIncludeNestedErrorsHeadersOrUrls() {
        AppLogger.init(RuntimeEnvironment.getApplication())
        AppLogger.clearLog()
        ShadowLog.clear()
        AppLogger.e("request failed", Exception("hidden-body", Exception("hidden-cause")))
        for (value in listOf("Authorization: Basic hidden", "Bearer hidden", "https://hidden.invalid/?q=1",
            "x-api-key: hidden", """{"api_key":"hidden"}""", "Cookie: hidden", "ok\nhidden")) {
            AppLogger.d("request $value")
        }
        val file = AppLogger.getLogFile()
        assertFalse(file.readText().contains("hidden"))
        assertTrue(file.readText().contains("request failed (Exception)"))
        assertTrue(ShadowLog.getLogsForTag("QQ_AI_HELPER").all { !it.msg.contains("hidden") && it.throwable == null })
        file.appendText("older log access_token=hidden\n")
        assertFalse(AppLogger.snapshot().contains("hidden"))
        AppLogger.clearLog()
    }
}
