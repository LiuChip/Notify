package com.example.qqaihelper.data

import android.content.pm.ApplicationInfo
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.agent.PythonResult
import com.example.qqaihelper.agent.PythonRunner
import com.example.qqaihelper.tools.DocumentFormat
import com.example.qqaihelper.tools.ToolApprovalRepository
import com.example.qqaihelper.tools.DocxPreviewException
import com.example.qqaihelper.tools.DocumentToolUnavailableException
import com.example.qqaihelper.tools.ThirdPartyToolPolicy
import com.example.qqaihelper.tools.ToolRepository
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppGraphDocumentRoutingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var graph: AppGraph

    @Before fun setUp() {
        ThirdPartyToolPolicy(context).disable()
        context.applicationInfo.flags = context.applicationInfo.flags or ApplicationInfo.FLAG_DEBUGGABLE
        HomeActivityGraphReset.reset()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @After fun tearDown() {
        if (::graph.isInitialized) graph.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun `approved unknown extension routes to its persisted script with a matching input suffix`() = runBlocking {
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
        val pending = graph.toolRepository.create("Course parser", listOf("course"), "Parse courses", "# proposal", false)
        var opens = 0
        graph.documentRuntimeOpenerForTests = { script ->
            opens++
            assertEquals(pending.scriptPath, script.absolutePath)
            object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    assertEquals(script.absolutePath, argv[1])
                    assertTrue(File(argv[2]).name.endsWith("input.course"))
                    return PythonResult.Completed(0, """{"ok":true,"text":"# Courses","images":[]}""", "")
                }
            }
        }
        assertThrows(DocumentToolUnavailableException::class.java) { runBlocking { graph.documentAdapter("course") } }
        assertEquals(0, opens)

        val approvals = ToolApprovalRepository(graph.toolRepository)
        approvals.approve(approvals.review(pending.id), "test-user", "2026-12-14T10:00:00Z")
        val preview = graph.documentAdapter("course").parse { "sample".byteInputStream() }
        assertEquals("# Courses", preview.markdown)
        preview.close()
        assertEquals(1, opens)
    }

    @Test fun `stale tool fails before document runner construction`() {
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
        val tool = graph.toolRepository.create("stale", listOf("docx"), "Read", "print('stale')", false)
        com.example.qqaihelper.tools.approvePendingToolForTest(graph.toolRepository, tool.id)
        graph.toolRepository.setStatus(tool.id, ToolRepository.STATUS_STALE)
        var runtimeOpens = 0
        graph.documentRuntimeOpenerForTests = {
            runtimeOpens++
            object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult = error("must not execute")
            }
        }

        val failure = assertThrows(DocumentToolUnavailableException::class.java) {
            runBlocking { graph.documentAdapter(DocumentFormat.DOCX) }
        }
        assertEquals(DocumentFormat.DOCX.extension, failure.extension)
        assertEquals(0, runtimeOpens)
    }

    @Test fun `explicit image tool selection executes only selected approved script`() = runBlocking {
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
        val selected = graph.toolRepository.create("Selected image reader", listOf("png"), "Read image", "print('selected')", false)
        com.example.qqaihelper.tools.approvePendingToolForTest(graph.toolRepository, selected.id)
        var executions = 0
        graph.documentRuntimeOpenerForTests = { script ->
            assertEquals(selected.scriptPath, script.absolutePath)
            object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    executions++
                    assertTrue(File(argv[2]).name.endsWith("input.png"))
                    return PythonResult.Completed(0, """{"ok":true,"text":"OCR preview","images":[]}""", "")
                }
            }
        }
        val adapter = graph.documentAdapter("png", selectedToolId = selected.id)
        val preview = adapter.parse { byteArrayOf(1, 2, 3).inputStream() }
        assertEquals("OCR preview", preview.markdown)
        graph.thirdPartyToolPolicy.disable()
        assertThrows(DocumentToolUnavailableException::class.java) {
            runBlocking { adapter.parse { byteArrayOf(1, 2, 3).inputStream() } }
        }
        assertEquals(1, executions)
        preview.close()
    }

    @Test fun `normal third party adapter executes its persisted script path`() = runBlocking {
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
        val tool = graph.toolRepository.create("normal", listOf("docx"), "Read", "print('selected')", false)
        com.example.qqaihelper.tools.approvePendingToolForTest(graph.toolRepository, tool.id)
        var openedScript: File? = null
        var executedScript: File? = null
        graph.documentRuntimeOpenerForTests = { script ->
            openedScript = script
            object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    executedScript = File(argv[1])
                    return PythonResult.Completed(0, """{"ok":true,"text":"converted","images":[]}""", "")
                }
            }
        }

        graph.documentAdapter(DocumentFormat.DOCX).parse { "input".byteInputStream() }.close()

        assertEquals(File(tool.scriptPath), openedScript)
        assertEquals(File(tool.scriptPath), executedScript)
    }

    @Test fun `packaged PDF tool is registered and used without enabling third party tools`() = runBlocking {
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.disable()
        var opened: File? = null
        graph.documentRuntimeOpenerForTests = { script ->
            opened = script
            object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    writePdfManifest(argv[3], "# PDF text")
                    return PythonResult.Completed(0, """{"ok":true,"manifest":"manifest.json"}""", "")
                }
            }
        }
        val adapter = graph.documentAdapter(DocumentFormat.PDF)
        assertTrue(requireNotNull(graph.toolRepository.listByLru().single()).builtin)
        val preview = adapter.parse { "%PDF".byteInputStream() }
        assertTrue(preview.markdown.contains("# PDF text"))
        assertEquals(File(requireNotNull(graph.toolRepository.listByLru().single()).scriptPath), opened)
        preview.close()
    }

    @Test fun `release packaged PDF tool remains deterministic and does not require third party policy`() = runBlocking {
        context.applicationInfo.flags = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.disable()
        var executions = 0
        graph.documentRuntimeOpenerForTests = {
            object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    executions++
                    writePdfManifest(argv[3], "release parser")
                    return PythonResult.Completed(0, """{"ok":true,"manifest":"manifest.json"}""", "")
                }
            }
        }
        val preview = graph.documentAdapter(DocumentFormat.PDF).parse { "%PDF".byteInputStream() }
        assertTrue(preview.markdown.contains("release parser"))
        assertEquals(1, executions)
        preview.close()
    }

    @Test fun `runtime unavailable before tool invocation does not count as tool failure`() {
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
        val tool = graph.toolRepository.create("normal", listOf("docx"), "Read", "print('selected')", false)
        com.example.qqaihelper.tools.approvePendingToolForTest(graph.toolRepository, tool.id)
        graph.documentRuntimeOpenerForTests = { null }

        repeat(3) {
            val failure = assertThrows(DocxPreviewException::class.java) {
                runBlocking { graph.documentAdapter(DocumentFormat.DOCX) }
            }
            assertEquals(DocxPreviewException.Reason.RUNTIME_UNAVAILABLE, failure.reason)
        }
        val afterFailures = requireNotNull(graph.toolRepository.get(tool.id))
        assertEquals(0, afterFailures.failureCount)
        assertEquals(ToolRepository.STATUS_NORMAL, afterFailures.status)
    }

    @Test fun `disabled third party policy still allows only packaged PDF tool`() = runBlocking {
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.disable()
        var calls = 0
        graph.documentRuntimeOpenerForTests = { script ->
            assertTrue(graph.toolRepository.listByLru().single().builtin)
            object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    calls++
                    writePdfManifest(argv[3], "bundled only")
                    return PythonResult.Completed(0, """{"ok":true,"manifest":"manifest.json"}""", "")
                }
            }
        }
        val preview = graph.documentAdapter(DocumentFormat.PDF).parse { "%PDF".byteInputStream() }
        assertTrue(preview.markdown.contains("bundled only"))
        assertEquals(1, calls)
        preview.close()
    }

    @Test fun `disabling third party policy before parsing prevents execution`() {
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
        val tool = graph.toolRepository.create("normal", listOf("docx"), "Read", "print('selected')", false)
        com.example.qqaihelper.tools.approvePendingToolForTest(graph.toolRepository, tool.id)
        var executions = 0
        graph.documentRuntimeOpenerForTests = {
            object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    executions++
                    return PythonResult.Completed(0, """{"ok":true,"text":"converted","images":[]}""", "")
                }
            }
        }
        val adapter = runBlocking { graph.documentAdapter(DocumentFormat.DOCX) }
        graph.thirdPartyToolPolicy.disable()

        assertThrows(DocumentToolUnavailableException::class.java) {
            runBlocking { adapter.parse { "input".byteInputStream() } }
        }
        assertEquals(0, executions)
        assertEquals(0, requireNotNull(graph.toolRepository.get(tool.id)).failureCount)
    }

    @Test fun `tool made stale after adapter selection is not executed`() {
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
        val tool = graph.toolRepository.create("normal", listOf("docx"), "Read", "print('selected')", false)
        com.example.qqaihelper.tools.approvePendingToolForTest(graph.toolRepository, tool.id)
        var executions = 0
        graph.documentRuntimeOpenerForTests = {
            object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    executions++
                    return PythonResult.Completed(0, """{"ok":true,"text":"converted","images":[]}""", "")
                }
            }
        }
        val adapter = runBlocking { graph.documentAdapter(DocumentFormat.DOCX) }
        graph.toolRepository.setStatus(tool.id, ToolRepository.STATUS_STALE)

        assertThrows(DocumentToolUnavailableException::class.java) {
            runBlocking { adapter.parse { "input".byteInputStream() } }
        }
        assertEquals(0, executions)
        assertEquals(0, requireNotNull(graph.toolRepository.get(tool.id)).failureCount)
    }

    @Test fun `debug builtin remains available when third party policy is disabled`() = runBlocking {
        graph = AppGraph(context)
        val builtin = graph.toolRepository.create("fixture", listOf("docx"), "Read", "print('builtin')", true)
        com.example.qqaihelper.tools.forceLegacyToolStatusForTest(graph.helper.writableDatabase, builtin.id, ToolRepository.STATUS_NORMAL)
        var opened: File? = null
        graph.documentRuntimeOpenerForTests = { script ->
            opened = script
            object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult =
                    PythonResult.Completed(0, """{"ok":true,"text":"builtin","images":[]}""", "")
            }
        }

        graph.documentAdapter(DocumentFormat.DOCX).parse { "input".byteInputStream() }.close()

        assertEquals(File(builtin.scriptPath), opened)
    }

    @Test fun `only third party document failures update recovery accounting`() {
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
        val thirdParty = graph.toolRepository.create("third-party", listOf("docx"), "Read", "print('third')", false)
        val builtIn = graph.toolRepository.create("debug-fixture", listOf("xlsx"), "Read", "print('builtin')", true)
        com.example.qqaihelper.tools.approvePendingToolForTest(graph.toolRepository, thirdParty.id)
        com.example.qqaihelper.tools.forceLegacyToolStatusForTest(graph.helper.writableDatabase, builtIn.id, ToolRepository.STATUS_NORMAL)
        val openedScripts = mutableListOf<File>()
        graph.documentRuntimeOpenerForTests = { script ->
            openedScripts += script
            object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult =
                    PythonResult.Completed(1, "", "conversion failed")
            }
        }

        assertThrows(DocxPreviewException::class.java) {
            runBlocking { graph.documentAdapter(DocumentFormat.DOCX).parse { "input".byteInputStream() } }
        }
        assertEquals(1, requireNotNull(graph.toolRepository.get(thirdParty.id)).failureCount)

        assertThrows(DocxPreviewException::class.java) {
            runBlocking { graph.documentAdapter(DocumentFormat.XLSX).parse { "input".byteInputStream() } }
        }
        val builtInAfterFailure = requireNotNull(graph.toolRepository.get(builtIn.id))
        assertEquals(0, builtInAfterFailure.failureCount)
        assertEquals(ToolRepository.STATUS_NORMAL, builtInAfterFailure.status)
        assertEquals(listOf(File(thirdParty.scriptPath), File(builtIn.scriptPath)), openedScripts)
    }
}

/** Avoid coupling routing tests to the process-global Activity graph. */
private object HomeActivityGraphReset {
    fun reset() = com.example.qqaihelper.HomeActivity.resetGraphForTests()
}

private fun writePdfManifest(outputPath: String, text: String) {
    val output = File(outputPath)
    val structuredChunk = """{"pages":[{"number":1,"text":${org.json.JSONObject.quote(text)}}]}""".toByteArray(Charsets.UTF_8)
    File(output, "chunk-0001.json").writeBytes(structuredChunk)
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(structuredChunk)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    File(output, "manifest.json").writeText(
        """{"version":1,"pages":1,"chunks":[{"index":1,"startPage":1,"endPage":1,"file":"chunk-0001.json","bytes":${structuredChunk.size},"sha256":"$digest"}]}"""
    )
}
