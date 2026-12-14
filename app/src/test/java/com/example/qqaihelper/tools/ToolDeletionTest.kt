package com.example.qqaihelper.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.data.ScheduleDbHelper
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ToolDeletionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var helper: ScheduleDbHelper
    private lateinit var scripts: File
    private lateinit var repository: ToolRepository
    private lateinit var recovery: ToolRecovery

    @Before fun setUp() {
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        helper = ScheduleDbHelper(context)
        scripts = File(context.cacheDir, "tool-deletion-test").apply { deleteRecursively(); mkdirs() }
        repository = ToolRepository(helper, scripts)
        recovery = ToolRecovery(repository)
    }

    @After fun tearDown() {
        helper.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        scripts.deleteRecursively()
    }

    @Test fun `deletes stale version and linked pending descendants but not same name tools`() {
        val root = thirdParty("parser", "root source")
        forceLegacyToolStatusForTest(helper.writableDatabase, root.id, ToolRepository.STATUS_NORMAL)
        repository.setStatus(root.id, ToolRepository.STATUS_STALE)
        val linked = repository.createReplacement(root.id, root.extensions, root.description, "linked source")
        repository.approveReviewedReplacement(repository.reviewReplacement(linked.id), "reviewer", "2026-12-10T00:00:00Z")
        repository.setStatus(linked.id, ToolRepository.STATUS_STALE)
        val descendant = repository.createReplacement(linked.id, linked.extensions, linked.description, "descendant source")
        val unrelated = thirdParty("parser", "unrelated source")
        val builtin = repository.create("built-in", listOf("csv"), "builtin", "builtin source", true)

        assertEquals(3, recovery.deleteLineage(root.id))
        assertEquals(null, repository.get(root.id))
        assertEquals(null, repository.get(linked.id))
        assertEquals(null, repository.get(descendant.id))
        assertFalse(File(root.scriptPath).exists())
        assertFalse(File(linked.scriptPath).exists())
        assertFalse(File(descendant.scriptPath).exists())
        assertEquals("unrelated source", File(checkNotNull(repository.get(unrelated.id)).scriptPath).readText())
        assertTrue(repository.get(builtin.id)?.builtin == true)
    }

    @Test fun `deleting a stale version removes its linked ancestors and descendants`() {
        val root = thirdParty("parser", "root source")
        forceLegacyToolStatusForTest(helper.writableDatabase, root.id, ToolRepository.STATUS_NORMAL)
        repository.setStatus(root.id, ToolRepository.STATUS_STALE)
        val middle = repository.createReplacement(root.id, root.extensions, root.description, "middle source")
        repository.approveReviewedReplacement(repository.reviewReplacement(middle.id), "reviewer", "2026-12-10T00:00:00Z")
        repository.setStatus(middle.id, ToolRepository.STATUS_STALE)
        val leaf = repository.createReplacement(middle.id, middle.extensions, middle.description, "leaf source")

        assertEquals(3, recovery.deleteLineage(middle.id))
        listOf(root, middle, leaf).forEach { tool ->
            assertEquals(null, repository.get(tool.id))
            assertFalse(File(tool.scriptPath).exists())
        }
    }

    @Test fun `users can directly delete active third party tools but never builtins`() {
        val builtin = repository.create("built-in", listOf("txt"), "builtin", "builtin source", true)
        val normal = thirdParty("normal", "normal source").also {
            forceLegacyToolStatusForTest(helper.writableDatabase, it.id, ToolRepository.STATUS_NORMAL)
        }
        assertThrows(IllegalStateException::class.java) { recovery.deleteLineage(builtin.id) }
        assertEquals(1, recovery.deleteLineage(normal.id))
        assertTrue(File(builtin.scriptPath).isFile)
        assertFalse(File(normal.scriptPath).exists())
        assertEquals(null, repository.get(normal.id))
    }

    @Test fun `restores source and database after rename failure`() {
        val root = thirdParty("parser", "root source")
        forceLegacyToolStatusForTest(helper.writableDatabase, root.id, ToolRepository.STATUS_NORMAL)
        repository.setStatus(root.id, ToolRepository.STATUS_STALE)
        repository.deletionFailureInjector = { if (it == "after_source_rename:0") error("injected rename failure") }

        assertThrows(IllegalStateException::class.java) { recovery.deleteLineage(root.id) }
        assertEquals(ToolRepository.STATUS_STALE, repository.get(root.id)?.status)
        assertEquals("root source", File(root.scriptPath).readText())
        assertEquals(listOf("${root.id}.py"), scripts.listFiles()?.map { it.name })
    }

    @Test fun `rolls back database mutation and restores sources on transaction failure`() {
        val root = thirdParty("parser", "root source")
        forceLegacyToolStatusForTest(helper.writableDatabase, root.id, ToolRepository.STATUS_NORMAL)
        repository.setStatus(root.id, ToolRepository.STATUS_STALE)
        val child = repository.createReplacement(root.id, root.extensions, root.description, "child source")
        repository.deletionFailureInjector = { if (it == "after_db_mutation") error("injected db failure") }

        assertThrows(IllegalStateException::class.java) { recovery.deleteLineage(root.id) }
        assertEquals(ToolRepository.STATUS_STALE, repository.get(root.id)?.status)
        assertTrue(repository.get(child.id) != null)
        assertEquals("root source", File(root.scriptPath).readText())
        assertEquals("child source", File(child.scriptPath).readText())
    }

    @Test fun `restores database and all source files when tombstone cleanup fails`() {
        val root = thirdParty("parser", "root source")
        forceLegacyToolStatusForTest(helper.writableDatabase, root.id, ToolRepository.STATUS_NORMAL)
        repository.setStatus(root.id, ToolRepository.STATUS_STALE)
        val child = repository.createReplacement(root.id, root.extensions, root.description, "child source")
        repository.deletionFailureInjector = {
            if (it == "during_tombstone_cleanup:0") error("injected cleanup failure")
        }

        assertThrows(IllegalStateException::class.java) { recovery.deleteLineage(root.id) }
        assertTrue(repository.get(root.id) != null)
        assertTrue(repository.get(child.id) != null)
        assertEquals("root source", File(root.scriptPath).readText())
        assertEquals("child source", File(child.scriptPath).readText())
    }

    @Test fun `tolerates a missing in-directory source file`() {
        val root = thirdParty("parser", "root source")
        forceLegacyToolStatusForTest(helper.writableDatabase, root.id, ToolRepository.STATUS_NORMAL)
        repository.setStatus(root.id, ToolRepository.STATUS_STALE)
        File(root.scriptPath).delete()

        assertEquals(1, recovery.deleteLineage(root.id))
        assertEquals(null, repository.get(root.id))
    }

    @Test fun `rejects symlinked source outside private directory`() {
        val root = thirdParty("parser", "root source")
        forceLegacyToolStatusForTest(helper.writableDatabase, root.id, ToolRepository.STATUS_NORMAL)
        repository.setStatus(root.id, ToolRepository.STATUS_STALE)
        val original = File(root.scriptPath)
        original.delete()
        val outside = File(context.cacheDir, "outside-tool-source.py").apply { writeText("outside") }
        java.nio.file.Files.createSymbolicLink(original.toPath(), outside.toPath())

        assertThrows(IllegalStateException::class.java) { recovery.deleteLineage(root.id) }
        assertEquals(ToolRepository.STATUS_STALE, repository.get(root.id)?.status)
        assertTrue(outside.isFile)
        assertTrue(java.nio.file.Files.isSymbolicLink(original.toPath()))
        outside.delete()
    }

    private fun thirdParty(name: String, source: String) = repository.create(
        name, listOf("txt"), "Parse text", source, builtin = false,
    )
}
