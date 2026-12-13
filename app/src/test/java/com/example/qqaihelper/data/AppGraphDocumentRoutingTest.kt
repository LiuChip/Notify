package com.example.qqaihelper.data

import android.content.pm.ApplicationInfo
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.agent.PythonResult
import com.example.qqaihelper.agent.PythonRunner
import com.example.qqaihelper.tools.DocumentFormat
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

    @Test fun `stale tool fails before document runner construction`() {
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
        val tool = graph.toolRepository.create("stale", listOf("docx"), "Read", "print('stale')", false)
        graph.toolRepository.setStatus(tool.id, ToolRepository.STATUS_NORMAL)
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

    @Test fun `normal third party adapter executes its persisted script path`() = runBlocking {
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
        val tool = graph.toolRepository.create("normal", listOf("docx"), "Read", "print('selected')", false)
        graph.toolRepository.setStatus(tool.id, ToolRepository.STATUS_NORMAL)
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

    @Test fun `missing tool is typed and never falls back to a packaged converter`() {
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
        var runtimeOpens = 0
        graph.documentRuntimeOpenerForTests = {
            runtimeOpens++
            object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult = error("must not execute")
            }
        }

        val failure = assertThrows(DocumentToolUnavailableException::class.java) {
            runBlocking { graph.documentAdapter(DocumentFormat.PDF) }
        }
        assertEquals(DocumentFormat.PDF.extension, failure.extension)
        assertEquals(0, runtimeOpens)
        assertNull(graph.toolRepository.listByLru().singleOrNull())
    }

    @Test fun `release never executes a built in converter`() {
        context.applicationInfo.flags = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
        graph = AppGraph(context)
        val builtin = graph.toolRepository.create("builtin", listOf("docx"), "Read", "print('builtin')", true)
        graph.toolRepository.setStatus(builtin.id, ToolRepository.STATUS_NORMAL)
        var runtimeOpens = 0
        graph.documentRuntimeOpenerForTests = {
            runtimeOpens++
            error("release must not execute built-in converter")
        }
        assertThrows(DocumentToolUnavailableException::class.java) {
            runBlocking { graph.documentAdapter(DocumentFormat.DOCX) }
        }
        assertEquals(0, runtimeOpens)
    }

    @Test fun `runtime unavailable before tool invocation does not count as tool failure`() {
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
        val tool = graph.toolRepository.create("normal", listOf("docx"), "Read", "print('selected')", false)
        graph.toolRepository.setStatus(tool.id, ToolRepository.STATUS_NORMAL)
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

    @Test fun `disabled third party tool is unavailable before runtime construction`() {
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.disable()
        val tool = graph.toolRepository.create("normal", listOf("pdf"), "Read", "print('selected')", false)
        graph.toolRepository.setStatus(tool.id, ToolRepository.STATUS_NORMAL)
        var runtimeOpens = 0
        graph.documentRuntimeOpenerForTests = {
            runtimeOpens++
            error("disabled third-party script must not run")
        }

        assertThrows(DocumentToolUnavailableException::class.java) {
            runBlocking { graph.documentAdapter(DocumentFormat.PDF) }
        }
        assertEquals(0, runtimeOpens)
    }

    @Test fun `disabling third party policy before parsing prevents execution`() {
        graph = AppGraph(context)
        graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
        val tool = graph.toolRepository.create("normal", listOf("docx"), "Read", "print('selected')", false)
        graph.toolRepository.setStatus(tool.id, ToolRepository.STATUS_NORMAL)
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
        graph.toolRepository.setStatus(tool.id, ToolRepository.STATUS_NORMAL)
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
        graph.toolRepository.setStatus(builtin.id, ToolRepository.STATUS_NORMAL)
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
        graph.toolRepository.setStatus(thirdParty.id, ToolRepository.STATUS_NORMAL)
        graph.toolRepository.setStatus(builtIn.id, ToolRepository.STATUS_NORMAL)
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
