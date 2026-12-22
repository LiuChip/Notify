package com.example.qqaihelper.tools

import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.ScheduleDbHelper
import java.io.File
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** All inputs and approved code are fixed local fixtures in the isolated automation package. */
class PackagedToolDeviceTest {
    private fun withGraph(test: suspend (AppGraph) -> Unit) = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(target.packageName == "com.github.liuchip.notify.automation")
        assumeTrue(InstrumentationRegistry.getArguments().getString("packagedPython") == "true")
        HomeActivity.resetGraphForTests()
        target.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        val graph = AppGraph(target)
        try {
            test(graph)
        } finally {
            graph.thirdPartyToolPolicy.disable()
            graph.close()
            target.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        }
    }

    @Test fun builtInHealthDetectsChangedOutputAndRecoversAfterReenable() = withGraph { graph ->
        val repo = graph.toolRepository
        val healthy = graph.checkBuiltInToolHealth()
        val id = healthy.keys.single()
        assertEquals(ToolHealthChecker.Status.HEALTHY, healthy[id])
        val sample = checkNotNull(repo.builtInHealthSample(id)).file
        val original = sample.readBytes()
        try {
            val changed = java.io.ByteArrayOutputStream()
            java.util.zip.ZipInputStream(original.inputStream()).use { input ->
                java.util.zip.ZipOutputStream(changed).use { output ->
                    while (true) {
                        val entry = input.nextEntry ?: break
                        output.putNextEntry(java.util.zip.ZipEntry(entry.name))
                        if (entry.name == "word/document.xml") {
                            val xml = input.readBytes().decodeToString()
                            output.write(xml.replace("<w:t>", "<w:t>QA changed ").toByteArray())
                        } else input.copyTo(output)
                        output.closeEntry()
                    }
                }
            }
            sample.writeBytes(changed.toByteArray())
            assertEquals(ToolHealthChecker.Status.STALE, graph.checkBuiltInToolHealth()[id])
            assertEquals(ToolRepository.STATUS_STALE, repo.get(id)?.status)
        } finally {
            sample.writeBytes(original)
        }
        repo.setStatus(id, ToolRepository.STATUS_NORMAL)
        assertEquals(ToolHealthChecker.Status.HEALTHY, graph.checkBuiltInToolHealth()[id])
    }

    @Test fun courseRequiresReviewAndThreeRealConversionFailuresRequireRepair() = withGraph { graph ->
        val source = """
            import sys, json
            text = open(sys.argv[1], encoding='utf-8').read()
            if not text.startswith('v1:'): sys.exit(2)
            print(json.dumps(dict(ok=True, text=text[3:], images=[])))
        """.trimIndent()
        val repo = graph.toolRepository
        val policy = graph.thirdPartyToolPolicy
        val reviews = graph.toolApprovalRepository
        graph.toolLearningLlmClientForTests = object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                assertFalse(user.contains("Math 09:00"))
                return JSONObject().put("name", "QA course").put("extensions", JSONArray().put("course"))
                    .put("description", "Parse course").put("source", source).toString()
            }
        }
        suspend fun denied(id: Long) {
            val failure = runCatching { graph.documentAdapter("course", selectedToolId = id) }.exceptionOrNull()
            assertTrue(failure is DocumentToolUnavailableException)
        }
        policy.enableAfterAcknowledgement()
        val tool = graph.toolLearningAgent.propose("course", "weekly course schedule").tool
        val script = File(tool.scriptPath)
        val modified = script.lastModified()
        assertTrue(modified > 0L)
        denied(tool.id)
        val review = reviews.review(tool.id)
        assertEquals(source, review.source)
        reviews.approve(review, "fixture")
        val adapter = graph.documentAdapter("course", selectedToolId = tool.id)
        policy.disable()
        val disabled = runCatching { adapter.parse { error("Disabled tool read input") } }.exceptionOrNull()
        assertTrue(disabled is DocumentToolUnavailableException)
        policy.enableAfterAcknowledgement()
        adapter.parse { "v1:Math 09:00".byteInputStream() }.use { assertEquals("Math 09:00", it.markdown) }
        repeat(3) { index ->
            val error = runCatching { adapter.parse { "v2:Math 09:00".byteInputStream() } }.exceptionOrNull()
            assertEquals(DocxPreviewException.Reason.CONVERSION_FAILED, (error as? DocxPreviewException)?.reason)
            assertEquals(index + 1, repo.get(tool.id)?.failureCount)
        }
        assertEquals(ToolRepository.STATUS_STALE, repo.get(tool.id)?.status)
        denied(tool.id)
        val fixed = source.replace("v1:", "v2:")
        val replacement = ToolRecovery(repo).saveManualRepair(tool.id, fixed)
        denied(replacement.id)
        val repair = repo.reviewReplacement(replacement.id)
        assertEquals(fixed, repair.source)
        repo.approveReviewedReplacement(repair, "fixture", Instant.now().toString())
        graph.documentAdapter("course").parse { "v2:Math 09:00".byteInputStream() }.use {
            assertEquals("Math 09:00", it.markdown)
        }
        assertEquals(modified, script.lastModified())
        assertEquals(source, script.readText())
    }
}
