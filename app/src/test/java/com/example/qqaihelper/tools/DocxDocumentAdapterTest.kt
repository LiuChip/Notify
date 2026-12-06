package com.example.qqaihelper.tools

import com.example.qqaihelper.agent.PythonResult
import com.example.qqaihelper.agent.PythonRunner
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DocxDocumentAdapterTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun returnsMarkdownAndPrivateImagesAndCleansOnClose() = runBlocking {
        val root = temp.newFolder()
        val script = File(root, "converter.py")
        val adapter = DocxDocumentAdapter(root, script, runner { args, timeout ->
            assertEquals(listOf("python3", script.absolutePath), args.take(2))
            assertEquals(90_000L, timeout)
            assertEquals("document", File(args[2]).readText())
            File(args[3], "image-1.png").writeText("fixture")
            PythonResult.Completed(0, """{"ok":true,"text":"# Title","images":["image-1.png"]}""", "")
        })
        val preview = adapter.parse { "document".byteInputStream() }
        val image = preview.images.single()
        preview.use {
            assertEquals("# Title", it.markdown)
            assertEquals("fixture", image.readText())
        }
        assertFalse(image.exists())
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun rejectsNonLocalImagesAndCleansWorkspace() = runBlocking {
        val root = temp.newFolder()
        val adapter = DocxDocumentAdapter(root, File(root, "converter.py"), runner { _, _ ->
            PythonResult.Completed(0, """{"ok":true,"text":"test","images":["../image-1.png"]}""", "")
        })
        expectFailure(DocxPreviewException.Reason.INVALID_OUTPUT) { adapter.parse { "doc".byteInputStream() } }
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun oversizedInputDoesNotRunConverter() = runBlocking {
        val root = temp.newFolder()
        val adapter = DocxDocumentAdapter(root, File(root, "converter.py"), runner { _, _ ->
            error("Converter must not run")
        })
        val endless = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = len
        }
        expectFailure(DocxPreviewException.Reason.INPUT_TOO_LARGE) { adapter.parse { endless } }
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun unavailableRuntimeCleansWorkspace() = runBlocking {
        val root = temp.newFolder()
        val adapter = DocxDocumentAdapter(root, File(root, "converter.py"), runner { _, _ ->
            PythonResult.Unavailable
        })
        expectFailure(DocxPreviewException.Reason.RUNTIME_UNAVAILABLE) { adapter.parse { "doc".byteInputStream() } }
        assertEquals(0, root.listFiles()!!.size)
    }

    private suspend fun expectFailure(reason: DocxPreviewException.Reason, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected $reason")
        } catch (failure: DocxPreviewException) {
            assertEquals(reason, failure.reason)
        }
    }

    private fun runner(block: (List<String>, Long) -> PythonResult) = object : PythonRunner {
        override suspend fun run(argv: List<String>, timeoutMs: Long) = block(argv, timeoutMs)
    }
}
