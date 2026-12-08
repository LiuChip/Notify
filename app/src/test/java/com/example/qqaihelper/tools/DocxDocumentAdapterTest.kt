package com.example.qqaihelper.tools

import com.example.qqaihelper.agent.PythonResult
import com.example.qqaihelper.agent.PythonRunner
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

    @Test fun stagesPdfAndXlsxWithTheirOwnExtensions() = runBlocking {
        for ((format, extension) in listOf(DocumentFormat.PDF to "pdf", DocumentFormat.XLSX to "xlsx")) {
            val root = temp.newFolder()
            val script = File(root, "${extension}_to_markdown.py")
            var staged: File? = null
            val adapter = DocxDocumentAdapter(root, script, runner { args, timeout ->
                assertEquals(listOf("python3", script.absolutePath), args.take(2))
                assertEquals(90_000L, timeout)
                staged = File(args[2])
                assertEquals("input.$extension", staged!!.name)
                assertEquals("sample", staged!!.readText())
                if (format == DocumentFormat.PDF) {
                    val out = File(args[3])
                    val chunk = File(out, "chunk-0001.json").apply { writeText("""{"pages":[{"number":1,"text":"Sample"}]}""") }
                    val hash = java.security.MessageDigest.getInstance("SHA-256").digest(chunk.readBytes())
                        .joinToString("") { "%02x".format(it) }
                    File(out, "manifest.json").writeText("""{"version":1,"pages":1,"chunks":[{"index":1,"startPage":1,"endPage":1,"file":"chunk-0001.json","bytes":${chunk.length()},"sha256":"$hash"}]}""")
                    PythonResult.Completed(0, """{"ok":true,"manifest":"manifest.json"}""", "")
                } else PythonResult.Completed(0, """{"ok":true,"text":"# Sample","images":[]}""", "")
            }, format)
            adapter.parse { "sample".byteInputStream() }.use {
                if (format == DocumentFormat.PDF) {
                    assertEquals("## Page 1\n\nSample", it.markdown)
                    assertEquals(1, it.chunks.size)
                    assertEquals("Sample", it.chunks.single().text)
                } else {
                    assertEquals("# Sample", it.markdown)
                    assertTrue(it.chunks.isEmpty())
                }
            }
            assertFalse(staged!!.exists())
            assertEquals(0, root.listFiles()!!.size)
        }
    }

    @Test fun readsValidatedPdfChunksFromManifest() = runBlocking {
        val root = temp.newFolder()
        val script = File(root, "pdf.py")
        val adapter = DocxDocumentAdapter(root, script, runner { args, _ ->
            val output = File(args[3])
            val chunk = File(output, "chunk-0001.json").apply { writeText("""{"pages":[{"number":1,"text":"Hello"}]}""") }
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(chunk.readBytes())
                .joinToString("") { "%02x".format(it) }
            File(output, "manifest.json").writeText("""{"version":1,"pages":1,"chunks":[{"index":1,"startPage":1,"endPage":1,"file":"chunk-0001.json","bytes":${chunk.length()},"sha256":"$hash"}]}""")
            PythonResult.Completed(0, """{"ok":true,"manifest":"manifest.json"}""", "")
        }, DocumentFormat.PDF)
        adapter.parse { "pdf".byteInputStream() }.use {
            assertEquals("## Page 1\n\nHello", it.markdown)
            assertEquals(1, it.chunks.size)
            assertEquals(1, it.chunks.single().startPage)
            assertEquals("Hello", it.chunks.single().text)
            assertEquals("chunk-0001.json", it.chunks.single().file.name)
        }
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun rejectsPdfManifestWithTraversalAndCleansWorkspace() = runBlocking {
        val root = temp.newFolder()
        val adapter = DocxDocumentAdapter(root, File(root, "pdf.py"), runner { args, _ ->
            File(args[3], "manifest.json").writeText("""{"version":1,"pages":1,"chunks":[{"index":1,"startPage":1,"endPage":1,"file":"../escape","bytes":1,"sha256":"${"0".repeat(64)}"}]}""")
            PythonResult.Completed(0, """{"ok":true,"manifest":"manifest.json"}""", "")
        }, DocumentFormat.PDF)
        expectFailure(DocxPreviewException.Reason.INVALID_OUTPUT) { adapter.parse { "pdf".byteInputStream() } }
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

    @Test fun cancellationCleansPartiallyWrittenPreview() = runBlocking {
        val root = temp.newFolder()
        val started = CompletableDeferred<Unit>()
        val adapter = DocxDocumentAdapter(root, File(root, "converter.py"), runner { args, _ ->
            File(args[3], "image-1.png").writeText("partial")
            started.complete(Unit)
            awaitCancellation()
        })
        val job = launch { adapter.parse { "doc".byteInputStream() }.close() }
        try {
            withTimeout(5_000) { started.await() }
        } finally {
            job.cancelAndJoin()
        }
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun oversizedOutputCleansWorkspace() = runBlocking {
        val root = temp.newFolder()
        val adapter = DocxDocumentAdapter(root, File(root, "converter.py"), runner { _, _ ->
            PythonResult.Completed(0, "x".repeat(64 * 1024 + 1), "")
        })
        expectFailure(DocxPreviewException.Reason.OUTPUT_TOO_LARGE) { adapter.parse { "doc".byteInputStream() } }
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun rejectsImageSymlinkAndLeavesItsTargetIntact() = runBlocking {
        val root = temp.newFolder()
        val outside = temp.newFile().apply { writeText("keep") }
        val adapter = DocxDocumentAdapter(root, File(root, "converter.py"), runner { args, _ ->
            Files.createSymbolicLink(File(args[3], "image-1.png").toPath(), outside.toPath())
            PythonResult.Completed(0, """{"ok":true,"text":"test","images":["image-1.png"]}""", "")
        })
        expectFailure(DocxPreviewException.Reason.INVALID_OUTPUT) { adapter.parse { "doc".byteInputStream() } }
        assertEquals("keep", outside.readText())
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun confirmsOnlyEditedTextOnceAndReleasesPreview() = runBlocking {
        val root = temp.newFolder()
        val preview = localPreview(root)
        val session = DocumentPreviewSession("content://test/doc", preview)
        assertEquals("Original", session.markdown)
        assertNull(session.confirm("  "))
        assertEquals(1, root.listFiles()!!.size)
        assertEquals(ConfirmedDocument("Edited", "content://test/doc"), session.confirm("Edited"))
        assertNull(session.confirm("Again"))
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun cancelledPreviewReleasesFilesAndCannotBeConfirmed() = runBlocking {
        val root = temp.newFolder()
        val session = DocumentPreviewSession("content://test/doc", localPreview(root))
        session.close()
        session.close()
        assertNull(session.confirm("Edited"))
        assertEquals(0, root.listFiles()!!.size)
    }

    private suspend fun localPreview(root: File): DocxPreview =
        DocxDocumentAdapter(root, File(root, "converter.py"), runner { _, _ ->
            PythonResult.Completed(0, """{"ok":true,"text":"Original","images":[]}""", "")
        }).parse { "doc".byteInputStream() }

    private suspend fun expectFailure(reason: DocxPreviewException.Reason, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected $reason")
        } catch (failure: DocxPreviewException) {
            assertEquals(reason, failure.reason)
        }
    }

    private fun runner(block: suspend (List<String>, Long) -> PythonResult) = object : PythonRunner {
        override suspend fun run(argv: List<String>, timeoutMs: Long) = block(argv, timeoutMs)
    }
}
