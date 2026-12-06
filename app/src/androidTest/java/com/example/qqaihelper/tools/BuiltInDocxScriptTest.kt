package com.example.qqaihelper.tools

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BuiltInDocxScriptTest {
    @Test fun installsPdfAndXlsxSideBySide() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "document-scripts-").toFile()
        try {
            val installer = BuiltInDocxScript(root, context.assets)
            val expectedScripts = mapOf(
                DocumentFormat.PDF to "pdf_to_markdown.py",
                DocumentFormat.XLSX to "excel_to_markdown.py"
            )
            for ((format, name) in expectedScripts) {
                val script = installer.install(format)
                assertEquals(root.resolve(name).canonicalFile, script.canonicalFile)
                val expected = context.assets.open("tools/$name").use { it.readBytes() }
                assertArrayEquals(expected, script.readBytes())
            }
            assertEquals(expectedScripts.values.toSet(), root.list()!!.toSet())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun installsExactPackagedBytesAndReplacesStaleCopy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "docx-script-").toFile()
        try {
            val expected = context.assets.open("tools/docx_to_markdown.py").use { it.readBytes() }
            val installer = BuiltInDocxScript(root, context.assets)
            val script = installer.install()
            assertEquals(root.canonicalFile, script.canonicalFile.parentFile)
            assertArrayEquals(expected, script.readBytes())

            script.writeText("outdated")
            assertEquals(script, installer.install())
            assertArrayEquals(expected, script.readBytes())
            assertEquals(listOf(script.name), root.list()?.toList())
        } finally {
            root.deleteRecursively()
        }
    }
}
