package com.example.qqaihelper.agent

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.tools.ToolRepository
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatRuntimeAcceptanceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var graph: AppGraph
    private lateinit var space: ChatWorkspace
    private lateinit var catalog: ToolCatalog
    private var allow = true
    private val approvals = mutableListOf<String>()
    private val installed = mutableListOf<Long>()

    @Before fun setup() {
        assumeTrue(context.packageName == "com.github.liuchip.notify.automation")
        assumeTrue(InstrumentationRegistry.getArguments().getString("packagedPython") == "true")
        graph = AppGraph(context)
        space = ChatWorkspace(context, UUID.randomUUID().toString())
        val policy = ChatToolPolicy(context)
        ChatCapability.entries.forEach { policy.setEnabled(it, true) }
        graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
        catalog = ToolCatalog.chat(ChatCapabilities(graph, space, policy) { _, summary ->
            approvals.add(summary); allow
        }.tools(), policy)
    }

    @After fun cleanup() {
        if (!::graph.isInitialized) return
        installed.forEach { graph.toolRepository.deleteThirdPartyLineage(it) }
        space.clear()
        graph.thirdPartyToolPolicy.disable()
        context.getSharedPreferences("chat_tools", 0).edit().clear().commit()
        graph.close()
    }

    private suspend fun call(name: String, vararg fields: Pair<String, Any>): JSONObject =
        catalog.dispatch(name, JSONObject(mapOf(*fields)))

    @Test fun repeatedCatalogRefreshRegistersBundledDocumentToolsOnlyOnce() {
        repeat(2) { graph.ensureDocumentCatalog() }
        val builtin = graph.toolRepository.listByLru().filter { it.builtin }.flatMap { it.extensions }
        assertEquals(1, builtin.count { it == "pdf" })
        assertEquals(1, builtin.count { it == "xlsx" })
    }

    @Test fun realPythonReadsOnlyInjectedDataAndVerifiesOfflinePackages() = runBlocking {
        space.save("data.txt", "4\n6\n10".byteInputStream())
        val code = "import math\nprint(sum(int(x) for x in data.splitlines()), math.sqrt(144))"
        val result = call("run_python", "input_file" to "data.txt", "code" to code)
        assertEquals(result.toString(), "20 12.0", result.optString("stdout").trim())
        assertEquals("unsupported", call("run_python", "code" to "import os").getString("status"))
        for (name in listOf("openpyxl", "pypdf", "defusedxml", "et_xmlfile")) {
            val checked = call("install_dependency", "package" to name)
            assertEquals(checked.toString(), name, checked.optString("stdout").trim())
        }
        assertEquals("invalid_arguments", call("install_dependency", "package" to "--user unknown").getString("status"))
    }

    @Test fun livePipInstallsTransitiveWheelsForReviewedToolsOnly() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("livePip") == "true")
        val pip = graph.pipPackages
        assumeTrue(pip.installed().isEmpty())
        try {
            val requirements = "humanize==4.12.3 python-dateutil==2.9.0.post0"
            val first = call("install_dependency", "package" to requirements)
            assertEquals(first.toString(), "ok", first.getString("status"))
            assertTrue(first.getBoolean("changed"))
            val versions = pip.installed()
            assertEquals("4.12.3", versions["humanize"])
            assertEquals("2.9.0.post0", versions["python-dateutil"])
            assertNotNull(versions["six"])
            val again = call("execute_shell", "command" to "pip install humanize>=4,<5")
            assertEquals(again.toString(), false, again.getBoolean("changed"))
            assertEquals(versions, AppGraph(context).let { other ->
                try { other.pipPackages.installed() } finally { other.close() }
            })
            val missing = call("install_dependency", "package" to "humanize==99999.0")
            assertEquals(missing.toString(), "install_failed", missing.getString("status"))
            assertEquals(versions, pip.installed())
            val conflict = call("install_dependency", "package" to "requests==2.32.5 idna==2.4")
            assertEquals(conflict.toString(), "install_failed", conflict.getString("status"))
            assertEquals(versions, pip.installed())
            val builtin = call("install_dependency", "package" to "openpyxl==1.0")
            assertEquals(builtin.toString(), "install_failed", builtin.getString("status"))
            var checks = 0
            val revoked = runCatching {
                pip.install(PipRequest.parse("humanize==4.11.0")) {
                    if (++checks == 3) throw AgentPermissionDenied("install_dependency", RunPhase.CHAT)
                }
            }
            assertTrue(revoked.exceptionOrNull() is AgentPermissionDenied)
            assertEquals(versions, pip.installed())
            val update = call("execute_shell", "command" to "pip install humanize==4.11.0")
            assertEquals(update.toString(), "ok", update.getString("status"))
            assertEquals(versions + ("humanize" to "4.11.0"), pip.installed())

            val source = """
                import sys, json, humanize
                from dateutil.parser import isoparse
                with open(sys.argv[1], encoding='utf-8') as f:
                    year = isoparse(f.read()).year
                    print(json.dumps({'ok':True, 'text':humanize.intcomma(year), 'images':[]}))
            """.trimIndent()
            val created = call("create_tool", "name" to "Pip year QA", "extension" to "yearqa",
                "description" to "Humanize an ISO year", "source" to source)
            val id = created.getLong("tool_id")
            installed.add(id)
            space.save("input.yearqa", "2026-12-15".byteInputStream())
            suspend fun convert() = call("run_tool", "tool_id" to id, "name" to "input.yearqa")
            assertEquals("unavailable", convert().getString("status"))
            val review = graph.toolApprovalRepository.review(id)
            graph.toolApprovalRepository.approve(review, "QA reviewer")
            val converted = convert()
            assertEquals(converted.toString(), "2,026", converted.optString("text"))
            val test = java.io.File.createTempFile("isolation", ".py", context.cacheDir)
            try {
                test.writeText("import importlib.util\nassert importlib.util.find_spec('humanize') is None")
                val runner = graph.packagedPythonRuntime.open(listOf(test))!!
                val result = runner.run(listOf("python3", test.path), 5000L) as PythonResult.Completed
                assertEquals(result.stderr, 0, result.exitCode)
            } finally { test.delete() }
        } finally { pip.clear() }
        assertTrue(pip.installed().isEmpty())
    }

    @Test fun terminalHasFixedArgumentsAndHonorsRefusal() = runBlocking {
        space.save("测试 示例.txt", "hello".byteInputStream())
        for (cmd in listOf("cat ../a", "ls; echo test", "cat /a", "echo test | wc", "not-a-command")) {
            assertEquals("invalid_arguments", call("execute_shell", "command" to cmd).getString("status"))
        }
        assertTrue(approvals.isEmpty())
        assertEquals("hello", call("execute_shell", "command" to "cat 测试 示例.txt").getString("stdout"))
        assertTrue(call("execute_shell", "command" to "ls").getString("stdout").contains("测试 示例.txt"))
        assertTrue(call("execute_shell", "command" to "python3 --version").getString("stdout").startsWith("Python 3.14"))
        allow = false
        assertEquals("declined", call("execute_shell", "command" to "date").getString("status"))
    }

    @Test fun zipRoundTripRequiresReviewAndRunsWithRealDocumentAdapter() = runBlocking {
        val source = """
            import json, sys
            with open(sys.argv[1], encoding='utf-8') as f:
                print(json.dumps({'ok': True, 'text': f.read().upper(), 'images': []}))
        """.trimIndent()
        val result = call("create_tool", "name" to "Chat QA reader", "extension" to "chatqa",
            "description" to "Uppercase", "source" to source)
        assertEquals("pending", result.getString("status"))
        graph.toolRepository.deleteThirdPartyLineage(result.getLong("tool_id"))
        val imported = call("import_tool", "name" to result.getString("archive"))
        val id = imported.getLong("tool_id")
        installed.add(id)
        space.save("demo.chatqa", "accepted".byteInputStream())
        suspend fun run() = call("run_tool", "tool_id" to id, "name" to "demo.chatqa")
        assertEquals("unavailable", run().getString("status"))
        val review = graph.toolApprovalRepository.review(id)
        assertEquals(source, review.source)
        graph.toolApprovalRepository.approve(review, "QA reviewer")
        val converted = run()
        assertEquals(converted.toString(), "ACCEPTED", converted.optString("text"))
        graph.toolRepository.setStatus(id, ToolRepository.STATUS_STALE)
        assertEquals("unavailable", run().getString("status"))
        val updated = call("update_tool", "tool_id" to id, "description" to "Version 2", "source" to source)
        assertEquals("pending", updated.getString("status"))
        assertEquals(id, graph.toolRepository.get(updated.getLong("tool_id"))?.predecessorId)
    }
}
