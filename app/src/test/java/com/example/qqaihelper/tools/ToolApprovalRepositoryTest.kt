package com.example.qqaihelper.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.data.ScheduleDbHelper
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ToolApprovalRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var helper: ScheduleDbHelper
    private lateinit var scripts: File
    private lateinit var repository: ToolRepository
    private lateinit var approvals: ToolApprovalRepository

    @Before fun setUp() {
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        helper = ScheduleDbHelper(context)
        scripts = File(context.noBackupFilesDir, "tool-approval-test").apply { deleteRecursively(); mkdirs() }
        repository = ToolRepository(helper, scripts)
        approvals = ToolApprovalRepository(repository)
    }

    @After fun tearDown() {
        helper.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        scripts.deleteRecursively()
    }

    @Test fun `rejection keeps source audit and prevents routing`() {
        val pending = repository.create("Course reader", listOf("course"), "Read schedules", "# parse course", false)
        val review = approvals.review(pending.id)

        approvals.reject(review, "local-device-user", "2026-12-14T10:00:00Z")

        val rejected = requireNotNull(repository.get(pending.id))
        assertEquals(ToolRepository.STATUS_REJECTED, rejected.status)
        assertEquals("# parse course", File(rejected.scriptPath).readText())
        assertTrue(FormatRouter(repository, includeBuiltins = false, includeThirdParty = true).route("course") == null)
        helper.readableDatabase.rawQuery("SELECT action FROM audit_log WHERE reason LIKE ?", arrayOf("tool_id=${pending.id};%")).use {
            assertEquals(1, it.count)
            assertTrue(it.moveToFirst())
            assertEquals("tool_rejected", it.getString(0))
        }
    }

    @Test fun `approval requires the reviewed source to remain unchanged`() {
        val pending = repository.create("Course reader", listOf("course"), "Read schedules", "# parse course", false)
        val review = approvals.review(pending.id)
        File(pending.scriptPath).writeText("# modified after review")

        assertThrows(IllegalStateException::class.java) {
            approvals.approve(review, "local-device-user", "2026-12-14T10:00:00Z")
        }
        assertEquals(ToolRepository.STATUS_PENDING, repository.get(pending.id)?.status)
    }

    @Test fun `generic status mutation cannot approve or reject a pending tool`() {
        val pending = repository.create("Course reader", listOf("course"), "Read schedules", "# parse course", false)

        assertThrows(IllegalArgumentException::class.java) {
            repository.setStatus(pending.id, ToolRepository.STATUS_NORMAL)
        }
        assertThrows(IllegalArgumentException::class.java) {
            repository.setStatus(pending.id, ToolRepository.STATUS_REJECTED)
        }

        assertEquals(ToolRepository.STATUS_PENDING, repository.get(pending.id)?.status)
        assertEquals(null, repository.approvalFor(pending.id))
        helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM audit_log WHERE reason LIKE ?", arrayOf("tool_id=${pending.id};%")).use {
            assertTrue(it.moveToFirst())
            assertEquals(0, it.getInt(0))
        }
    }

    @Test fun `catalog capacity evicts least recently used entries without deleting scripts or audit`() {
        val limited = ToolRepository(helper, scripts, catalogCapacity = 2)
        val approvals = ToolApprovalRepository(limited)
        val tools = (1..3).map { index ->
            val tool = limited.create("Reader $index", listOf("ext$index"), "Description $index", "# source $index", false)
            approvals.approve(approvals.review(tool.id), "reviewer", "2026-12-14T10:00:00Z")
            tool
        }

        val catalog = limited.catalogDescriptions().joinToString("\n")

        assertTrue("ext1" !in catalog)
        assertTrue("ext2" in catalog)
        assertTrue("ext3" in catalog)
        tools.forEach { tool ->
            assertEquals(ToolRepository.STATUS_NORMAL, limited.get(tool.id)?.status)
            assertEquals("# source ${tool.name.last()}", File(tool.scriptPath).readText())
        }
        helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM audit_log WHERE action='tool_approved'", null).use {
            assertTrue(it.moveToFirst())
            assertEquals(3, it.getInt(0))
        }
    }

    @Test fun `approved new tool is normal and records reviewer without executing source`() {
        val pending = repository.create("Course reader", listOf("course"), "Read schedules", "# parse course", false)
        val review = approvals.review(pending.id)

        approvals.approve(review, "local-device-user", "2026-12-14T10:00:00Z")

        val approved = requireNotNull(repository.get(pending.id))
        assertEquals(ToolRepository.STATUS_NORMAL, approved.status)
        assertNotNull(repository.approvalFor(approved.id))
        assertEquals(0, approved.useCount)
        assertEquals(0, approved.successCount)
        assertEquals(approved.id, FormatRouter(repository, false, true).route("course")?.id)
    }
}
