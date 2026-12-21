package com.example.qqaihelper

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.runner.Description
import org.junit.runner.notification.RunListener

/** Opt in with -e listener com.example.qqaihelper.ForegroundTestListener on background-freezing devices. */
class ForegroundTestListener : RunListener() {
    private var current = 0

    override fun testStarted(description: Description) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        check(target.packageName == "com.github.liuchip.notify.automation")
        val progress = "messageAIHelper AUTOTEST · ${++current}\n\n" +
            "${description.testClass.simpleName}\n${description.methodName}"
        val intent = Intent(target, ForegroundTestActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("progress", progress)
        target.startActivity(intent)
    }
}
