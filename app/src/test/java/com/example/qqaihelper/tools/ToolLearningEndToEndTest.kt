package com.example.qqaihelper.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.ai.AnalysisCoordinator
import com.example.qqaihelper.agent.PythonRunner
import com.example.qqaihelper.agent.PythonResult
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.ScheduleDbHelper
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ToolLearningEndToEndTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var helper: ScheduleDbHelper
    private lateinit var toolsDirectory: File
    private lateinit var repository: ToolRepository

    @Before fun setUp() {
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        helper = ScheduleDbHelper(context)
        toolsDirectory = File(context.noBackupFilesDir, "tool-learning-e2e").apply { deleteRecursively(); mkdirs() }
        repository = ToolRepository(helper, toolsDirectory)
    }

    @After fun tearDown() {
        helper.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        toolsDirectory.deleteRecursively()
    }

    @Test fun `course proposal rejection approval preview and unified analysis are separated by review`() = runBlocking {
        var learningCalls = 0
        val model = object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                learningCalls++
                assertTrue(user.contains("course"))
                assertTrue(user.contains("weekly course schedule"))
                assertFalse(user.contains("SECRET_COURSE_CONTENT"))
                return """{"name":"Course reader","extensions":["course"],"description":"Parse course schedule","source":"# proposal"}"""
            }
        }
        var enabled = false
        val agent = ToolLearningAgent(repository, model) { enabled }
        runCatching { agent.propose("course", "weekly course schedule") }.onSuccess { error("disabled learning should fail") }
        assertEquals(0, learningCalls)

        enabled = true
        val rejectedDraft = agent.propose("course", "weekly course schedule")
        val rejectedSource = File(rejectedDraft.tool.scriptPath)
        val beforeReview = rejectedSource.lastModified()
        assertNull(FormatRouter(repository, includeBuiltins = false, includeThirdParty = true).route("course"))
        val approvals = ToolApprovalRepository(repository)
        approvals.reject(approvals.review(rejectedDraft.tool.id), "test-user", "2026-12-14T10:00:00Z")
        assertEquals(ToolRepository.STATUS_REJECTED, repository.get(rejectedDraft.tool.id)?.status)
        assertEquals(beforeReview, rejectedSource.lastModified())

        val approvedDraft = agent.propose("course", "weekly course schedule")
        val approvedSource = File(approvedDraft.tool.scriptPath)
        val sourceMtimeBeforeApproval = approvedSource.lastModified()
        assertNull(FormatRouter(repository, includeBuiltins = false, includeThirdParty = true).route("course"))
        val review = approvals.review(approvedDraft.tool.id)
        assertEquals(ToolRepository.STATUS_PENDING, review.tool.status)
        assertEquals("# proposal", review.source)
        assertEquals(sourceMtimeBeforeApproval, approvedSource.lastModified())
        approvals.approve(review, "test-user", "2026-12-14T10:01:00Z")
        assertEquals(approvedDraft.tool.id, FormatRouter(repository, includeBuiltins = false, includeThirdParty = true).route("course")?.id)

        var runnerCalls = 0
        val adapter = DocxDocumentAdapter(
            previewRoot = File(context.cacheDir, "course-preview"),
            script = approvedSource,
            runner = object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    runnerCalls++
                    assertEquals(approvedSource.absolutePath, argv[1])
                    assertTrue(File(argv[2]).name == "input.course")
                    assertTrue(File(argv[2]).readText().contains("SECRET_COURSE_CONTENT"))
                    return PythonResult.Completed(0, """{"ok":true,"text":"# Monday\\nMath 09:00","images":[]}""", "")
                }
            },
            format = DocumentFormat.DOCX,
            inputExtension = "course",
        )
        val preview = adapter.parse { "SECRET_COURSE_CONTENT".byteInputStream() }
        assertEquals(1, runnerCalls)
        assertTrue(preview.markdown.contains("Math 09:00"))
        val markdown = preview.markdown
        preview.close()

        var analysisPrompt = ""
        val analysisModel = object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                analysisPrompt = user
                return """{"action":"ignore","confidence":0.9,"reason":"course content inspected"}"""
            }
        }
        AnalysisCoordinator(com.example.qqaihelper.data.ItemRepository(helper),
            com.example.qqaihelper.data.ProfileRepository(helper), analysisModel,
            com.example.qqaihelper.data.AppGraph.SystemClock,
        ).analyze(AnalysisRequest(InputSource.DOCUMENT, markdown, null, null, "content://test/course"))
        assertTrue(analysisPrompt.contains("Math 09:00"))
        assertEquals(2, learningCalls)
        assertEquals(sourceMtimeBeforeApproval, approvedSource.lastModified())
    }

    @Test fun `stale course parser can be relearned and remains pending until separately approved`() = runBlocking {
        enabledLearning() .let { agent ->
            val first = agent.propose("course", "weekly course schedule").tool
            val approvals = ToolApprovalRepository(repository)
            approvals.approve(approvals.review(first.id), "test-user", "2026-12-14T10:00:00Z")
            assertEquals(ToolRepository.STATUS_STALE, ToolRecovery(repository).recordFailure(first.id, ToolRecovery.FailureReason.SAMPLE_MISMATCH).let { repository.get(first.id)?.status })
            val before = File(first.scriptPath).readText()
            val relearn = RelearnToolAgent(repository, toolsDirectory, proposalClient()) { true }
            val replacement = relearn.relearn(first.id, RelearnToolAgent.FailureReason.SAMPLE_MISMATCH).pendingTool
            assertEquals(ToolRepository.STATUS_PENDING, replacement.status)
            assertEquals(first.id, replacement.predecessorId)
            assertEquals(before, File(first.scriptPath).readText())
            assertNull(FormatRouter(repository, includeBuiltins = false, includeThirdParty = true).route("course"))
            val replacementReview = repository.reviewReplacement(replacement.id)
            repository.approveReviewedReplacement(replacementReview, "test-user", "2026-12-14T10:02:00Z")
            assertEquals(replacement.id, FormatRouter(repository, includeBuiltins = false, includeThirdParty = true).route("course")?.id)
            assertEquals(ToolRepository.STATUS_STALE, repository.get(first.id)?.status)
        }
    }

    private fun enabledLearning() = ToolLearningAgent(repository, proposalClient()) { true }

    private fun proposalClient() = object : LlmClient {
        override suspend fun complete(system: String, user: String, timeoutMs: Long): String =
            """{"name":"Course reader v2","extensions":["course"],"description":"Parse updated course schedule","source":"# replacement"}"""
    }
}
