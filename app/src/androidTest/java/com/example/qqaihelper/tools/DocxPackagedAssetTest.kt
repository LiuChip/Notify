package com.example.qqaihelper.tools

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DocxPackagedAssetTest {
    @Test fun defaultAppContainsBuiltInDocxConverter() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val script = assets.open("tools/docx_to_markdown.py").bufferedReader().use { it.readText() }
        assertTrue(script.contains("def main():"))
        assertTrue(script.contains("MAX_STDOUT_BYTES = 64 * 1024"))
    }
}
