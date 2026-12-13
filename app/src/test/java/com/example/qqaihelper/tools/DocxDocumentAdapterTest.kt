package com.example.qqaihelper.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.agent.PythonResult
import com.example.qqaihelper.agent.PythonRunner
import com.example.qqaihelper.data.ScheduleDbHelper
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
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
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var helper: ScheduleDbHelper
    private lateinit var scripts: File
    private lateinit var repository: ToolRepository
    private lateinit var recovery: ToolRecovery

    @Before fun setUp() {
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        helper = ScheduleDbHelper(context)
        scripts = File(context.cacheDir, "docx-adapter-test").apply { deleteRecursively(); mkdirs() }
        repository = ToolRepository(helper, scripts)
        recovery = ToolRecovery(repository)
    }

    @After fun tearDown() {
        helper.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        scripts.deleteRecursively()
    }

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

    @Test fun preservesExactPageTextAndBoundariesWithinAChunk() = runBlocking {
        val root = temp.newFolder()
        val adapter = DocxDocumentAdapter(root, File(root, "pdf.py"), runner { args, _ ->
            val output = File(args[3])
            val chunk = File(output, "chunk-0001.json").apply {
                writeText("""{"pages":[{"number":1,"text":"First\n\nParagraph"},{"number":2,"text":""},{"number":3,"text":" Last "}]}""")
            }
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(chunk.readBytes())
                .joinToString("") { "%02x".format(it) }
            File(output, "manifest.json").writeText("""{"version":1,"pages":3,"chunks":[{"index":1,"startPage":1,"endPage":3,"file":"chunk-0001.json","bytes":${chunk.length()},"sha256":"$hash"}]}""")
            PythonResult.Completed(0, """{"ok":true,"manifest":"manifest.json"}""", "")
        }, DocumentFormat.PDF)
        adapter.parse { "pdf".byteInputStream() }.use {
            assertEquals(listOf("First\n\nParagraph", "", " Last "), it.chunks.single().pageTexts)
        }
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

    @Test fun confirmsEditedPdfPagesInOrderAndReleasesChunkFiles() {
        val workspace = temp.newFolder()
        val first = File(workspace, "chunk-0001.json").apply { writeText("fixture") }
        val last = File(workspace, "chunk-0002.json").apply { writeText("fixture") }
        val session = DocumentPreviewSession("content://test/pdf", DocxPreview("Flat", emptyList(), workspace, listOf(
            PdfChunk(1, 1, 2, first, "First\n\nParagraph\n\n" , listOf("First\n\nParagraph", "")),
            PdfChunk(2, 3, 3, last, "Last", listOf("Last"))
        )))
        assertNull(session.confirm("Flat"))
        assertTrue(first.exists())
        assertEquals("First\n\nParagraph", session.pdfPages[0].text)
        assertEquals("", session.pdfPages[1].text)
        assertEquals("Last", session.pdfPages[2].text)
        session.editPdfPage(2, "Edited last")
        session.editPdfPage(0, "Edited first")
        val confirmed = checkNotNull(session.confirmPdf())
        assertEquals("content://test/pdf", confirmed.documentUri)
        assertEquals(listOf(1, 1, 2), confirmed.pages.map { it.chunkIndex })
        assertEquals(listOf(1, 2, 3), confirmed.pages.map { it.pageNumber })
        assertEquals(listOf("Edited first", "", "Edited last"), confirmed.pages.map { it.text })
        assertFalse(workspace.exists())
        assertNull(session.confirmPdf())
    }

    @Test fun cancelledPdfPreviewReleasesItsFilesAndCannotBeConfirmed() {
        val workspace = temp.newFolder()
        val chunk = File(workspace, "chunk-0001.json").apply { writeText("fixture") }
        val session = DocumentPreviewSession("content://test/pdf", DocxPreview("Flat", emptyList(), workspace,
            listOf(PdfChunk(1, 1, 1, chunk, "First", listOf("First")))))
        session.close()
        assertFalse(chunk.exists())
        assertNull(session.confirmPdf())
    }

    @Test fun thirdPartySuccessClearsFailuresOnlyAfterValidOutput() = runBlocking {
        val tool = activeThirdPartyTool()
        recovery.recordFailure(tool.id, ToolRecovery.FailureReason.EXECUTION_FAILED)
        recovery.recordFailure(tool.id, ToolRecovery.FailureReason.EXECUTION_FAILED)
        val root = temp.newFolder()
        val adapter = DocxDocumentAdapter(root, File(root, "converter.py"), runner { _, _ ->
            PythonResult.Completed(0, """{"ok":true,"text":"Recovered","images":[]}""", "")
        }, toolId = tool.id, recovery = recovery)

        adapter.parse { "doc".byteInputStream() }.use { assertEquals("Recovered", it.markdown) }

        assertEquals(0, repository.get(tool.id)?.failureCount)
        assertNull(repository.recoveryReason(tool.id))
        assertEquals(ToolRepository.STATUS_NORMAL, repository.get(tool.id)?.status)
    }

    @Test fun thirdPartyExecutionFailuresRecordExecutionFailedAndPreservePreviewReasons() = runBlocking {
        val cases = listOf(
            PythonResult.Completed(1, "", "failed") to DocxPreviewException.Reason.CONVERSION_FAILED,
            PythonResult.Completed(0, "not json", "") to DocxPreviewException.Reason.INVALID_OUTPUT,
            PythonResult.Unavailable to DocxPreviewException.Reason.RUNTIME_UNAVAILABLE,
            PythonResult.TimedOut to DocxPreviewException.Reason.TIMED_OUT,
            PythonResult.OutputLimitExceeded to DocxPreviewException.Reason.OUTPUT_TOO_LARGE,
        )
        val tool = activeThirdPartyTool()
        val root = temp.newFolder()
        for ((result, reason) in cases) {
            forceLegacyToolStatusForTest(helper.writableDatabase, tool.id, ToolRepository.STATUS_NORMAL)
            val adapter = DocxDocumentAdapter(root, File(root, "converter.py"), runner { _, _ -> result },
                toolId = tool.id, recovery = recovery)

            expectFailure(reason) { adapter.parse { "doc".byteInputStream() } }
        }

        assertEquals(ToolRepository.STATUS_STALE, repository.get(tool.id)?.status)
        assertEquals(5, repository.get(tool.id)?.failureCount)
        assertEquals("execution_failed", repository.recoveryReason(tool.id))
    }

    @Test fun adapterWithoutToolIdDoesNotUseThirdPartyAccounting() = runBlocking {
        val tool = activeThirdPartyTool()
        val root = temp.newFolder()
        val adapter = DocxDocumentAdapter(root, File(root, "converter.py"), runner { _, _ ->
            PythonResult.Completed(1, "", "failed")
        })

        expectFailure(DocxPreviewException.Reason.CONVERSION_FAILED) {
            adapter.parse { "doc".byteInputStream() }
        }

        assertEquals(0, repository.get(tool.id)?.failureCount)
        assertEquals(ToolRepository.STATUS_NORMAL, repository.get(tool.id)?.status)
    }

    @Test fun toolIdAndRecoveryMustBeProvidedTogether() {
        val root = temp.newFolder()
        val runner = runner { _, _ -> PythonResult.Unavailable }

        assertThrows(IllegalArgumentException::class.java) {
            DocxDocumentAdapter(root, File(root, "converter.py"), runner, toolId = 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DocxDocumentAdapter(root, File(root, "converter.py"), runner, recovery = recovery)
        }
    }

    @Test fun cancellationDoesNotRecordThirdPartySuccessOrFailure() = runBlocking {
        val tool = activeThirdPartyTool()
        recovery.recordFailure(tool.id, ToolRecovery.FailureReason.EXECUTION_FAILED)
        val root = temp.newFolder()
        val started = CompletableDeferred<Unit>()
        val adapter = DocxDocumentAdapter(root, File(root, "converter.py"), runner { _, _ ->
            started.complete(Unit)
            awaitCancellation()
        }, toolId = tool.id, recovery = recovery)

        val job = launch { adapter.parse { "doc".byteInputStream() } }
        withTimeout(5_000) { started.await() }
        job.cancelAndJoin()

        assertEquals(1, repository.get(tool.id)?.failureCount)
        assertEquals("execution_failed", repository.recoveryReason(tool.id))
        assertEquals(ToolRepository.STATUS_NORMAL, repository.get(tool.id)?.status)
    }

    @Test fun cancellationAfterValidRunnerOutputDoesNotRecordThirdPartySuccess() = runBlocking {
        val tool = activeThirdPartyTool()
        recovery.recordFailure(tool.id, ToolRecovery.FailureReason.EXECUTION_FAILED)
        val root = temp.newFolder()
        val adapter = DocxDocumentAdapter(root, File(root, "converter.py"), runner { _, _ ->
            currentCoroutineContext().cancel()
            PythonResult.Completed(0, """{"ok":true,"text":"Late","images":[]}""", "")
        }, toolId = tool.id, recovery = recovery)

        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            adapter.parse { "doc".byteInputStream() }
        }
        withTimeout(5_000) { job.join() }
        assertTrue(job.isCancelled)

        assertEquals(1, repository.get(tool.id)?.failureCount)
        assertEquals("execution_failed", repository.recoveryReason(tool.id))
        assertEquals(ToolRepository.STATUS_NORMAL, repository.get(tool.id)?.status)
    }

    @Test fun concurrentStaleTransitionPreservesSuccessAndFailureOutcomes() = runBlocking {
        val root = temp.newFolder()
        for (result in listOf(
            PythonResult.Completed(0, """{"ok":true,"text":"Converted","images":[]}""", ""),
            PythonResult.Completed(0, "not json", ""),
        )) {
            val tool = activeThirdPartyTool()
            val adapter = DocxDocumentAdapter(root, File(root, "converter.py"), runner { _, _ ->
                repository.setStatus(tool.id, ToolRepository.STATUS_STALE)
                result
            }, toolId = tool.id, recovery = recovery)

            if ((result as PythonResult.Completed).stdout == "not json") {
                expectFailure(DocxPreviewException.Reason.INVALID_OUTPUT) {
                    adapter.parse { "doc".byteInputStream() }
                }
            } else {
                adapter.parse { "doc".byteInputStream() }.use { assertEquals("Converted", it.markdown) }
            }
            assertEquals(0, repository.get(tool.id)?.failureCount)
            assertEquals(ToolRepository.STATUS_STALE, repository.get(tool.id)?.status)
            context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        }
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

    private fun activeThirdPartyTool(): ToolRepository.Tool = repository.create(
        "third-party parser", listOf("docx"), "Parse documents", "source", builtin = false,
    ).also { forceLegacyToolStatusForTest(helper.writableDatabase, it.id, ToolRepository.STATUS_NORMAL) }

    private fun runner(block: suspend (List<String>, Long) -> PythonResult) = object : PythonRunner {
        override suspend fun run(argv: List<String>, timeoutMs: Long) = block(argv, timeoutMs)
    }
}
