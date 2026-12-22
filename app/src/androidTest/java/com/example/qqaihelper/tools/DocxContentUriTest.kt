package com.example.qqaihelper.tools

import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.agent.PythonResult
import com.example.qqaihelper.agent.PythonRunner
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DocxContentUriTest {
    @Test fun copiesContentUriIntoPrivateConverterInput() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixtures = File(context.filesDir, "qa-fixtures").apply { mkdirs() }
        val root = Files.createTempDirectory(fixtures.toPath(), "docx-uri-test-").toFile()
        try {
            val source = File(root, "selected document.docx").apply { writeText("fixture") }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", source)
            val previews = File(root, "previews")
            val runner = object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    val copy = File(argv[2])
                    assertEquals(previews, copy.parentFile?.parentFile)
                    assertEquals("fixture", copy.readText())
                    return PythonResult.Completed(0, """{"ok":true,"text":"Preview","images":[]}""", "")
                }
            }
            DocxDocumentAdapter(previews, File(root, "converter.py"), runner)
                .parse(context.contentResolver, uri).use { assertEquals("Preview", it.markdown) }
            assertEquals(emptyList<String>(), previews.list()!!.toList())
        } finally {
            root.deleteRecursively()
        }
        Unit
    }
}
