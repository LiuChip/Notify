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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ToolRecoveryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var helper: ScheduleDbHelper
    private lateinit var scripts: File
    private lateinit var repository: ToolRepository
    private lateinit var recovery: ToolRecovery

    @Before fun setUp() {
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        helper = ScheduleDbHelper(context)
        scripts = File(context.cacheDir, "tool-recovery-test").apply { deleteRecursively(); mkdirs() }
        repository = ToolRepository(helper, scripts)
        recovery = ToolRecovery(repository)
    }

    @After fun tearDown() {
        helper.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        scripts.deleteRecursively()
    }

    @Test fun `status alone cannot replace approval and extension checks`() {
        val legacy = activeThirdPartyTool()
        assertThrows(DocumentToolUnavailableException::class.java) {
            repository.startIfNormal(legacy.id, "txt") { error("unexpected start") }
        }
        val tool = repository.create("reviewed", listOf("docx"), "Parse text", "source", builtin = false)
        approvePendingToolForTest(repository, tool.id)
        assertThrows(DocumentToolUnavailableException::class.java) {
            repository.startIfNormal(tool.id, "pdf") { error("unexpected start") }
        }
    }

    @Test fun `stale transition is serialized with the process start boundary`() {
        val tool = repository.create("reviewed", listOf("docx"), "Parse text", "source", builtin = false)
        approvePendingToolForTest(repository, tool.id)
        val executor = Executors.newFixedThreadPool(2)
        val startEntered = CountDownLatch(1)
        val releaseStart = CountDownLatch(1)
        val attemptingStaleTransition = CountDownLatch(1)
        val staleTransitionFinished = CountDownLatch(1)
        try {
            val start = executor.submit<String> {
                repository.startIfNormal(tool.id, "docx") {
                    startEntered.countDown()
                    check(releaseStart.await(2, TimeUnit.SECONDS))
                    "started"
                }
            }
            assertTrue(startEntered.await(2, TimeUnit.SECONDS))
            executor.submit {
                attemptingStaleTransition.countDown()
                repository.setStatus(tool.id, ToolRepository.STATUS_STALE)
                staleTransitionFinished.countDown()
            }
            assertTrue(attemptingStaleTransition.await(2, TimeUnit.SECONDS))
            assertFalse("stale transition must wait until process start is admitted", staleTransitionFinished.await(50, TimeUnit.MILLISECONDS))
            releaseStart.countDown()
            assertEquals("started", start.get(2, TimeUnit.SECONDS))
            assertTrue(staleTransitionFinished.await(2, TimeUnit.SECONDS))
            assertEquals(ToolRepository.STATUS_STALE, repository.get(tool.id)?.status)
            assertThrows(DocumentToolUnavailableException::class.java) {
                repository.startIfNormal(tool.id, "docx") { "must not start" }
            }
        } finally {
            releaseStart.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun `third consecutive failed run marks third party tool stale and retains source`() {
        val tool = activeThirdPartyTool()

        assertEquals(ToolRecovery.ExecutionState.ACTIVE, recovery.recordFailure(tool.id, ToolRecovery.FailureReason.EXECUTION_FAILED))
        assertEquals(ToolRecovery.ExecutionState.ACTIVE, recovery.recordFailure(tool.id, ToolRecovery.FailureReason.EXECUTION_FAILED))
        assertEquals(ToolRecovery.ExecutionState.STALE, recovery.recordFailure(tool.id, ToolRecovery.FailureReason.EXECUTION_FAILED))

        val stale = checkNotNull(repository.get(tool.id))
        assertEquals(ToolRepository.STATUS_STALE, stale.status)
        assertEquals("execution_failed", repository.recoveryReason(tool.id))
        assertTrue(File(tool.scriptPath).isFile)
        assertEquals("old source", File(tool.scriptPath).readText())
    }

    @Test fun `schema version four upgrades recovery reason without rebuilding existing catalog`() {
        val dbName = "tool-recovery-v4.db"
        context.deleteDatabase(dbName)
        val legacy = context.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null)
        val schemaBuilder = ScheduleDbHelper(context, dbName)
        schemaBuilder.createSchema(legacy, 4)
        legacy.execSQL("""INSERT INTO tool(name,extensions_json,description,script_path,status) VALUES('old','[\"txt\"]','old catalog','/private/old.py','stale')""")
        legacy.version = 4
        legacy.close()
        schemaBuilder.close()

        val upgraded = ScheduleDbHelper(context, dbName)
        try {
            val db = upgraded.readableDatabase
            val columns = db.rawQuery("PRAGMA table_info(tool)", null).use { cursor ->
                buildSet {
                    while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("name")))
                }
            }
            assertTrue("recovery_reason" in columns)
            assertEquals("old", db.rawQuery("SELECT name FROM tool WHERE id=1", null).use {
                assertTrue(it.moveToFirst()); it.getString(0)
            })
        } finally {
            upgraded.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test fun `successful execution resets consecutive failure count`() {
        val tool = activeThirdPartyTool()
        recovery.recordFailure(tool.id, ToolRecovery.FailureReason.EXECUTION_FAILED)
        recovery.recordFailure(tool.id, ToolRecovery.FailureReason.EXECUTION_FAILED)

        assertEquals(ToolRecovery.ExecutionState.ACTIVE, recovery.recordSuccess(tool.id))

        assertEquals(0, repository.get(tool.id)?.failureCount)
        assertEquals(null, repository.recoveryReason(tool.id))
        assertEquals(ToolRecovery.ExecutionState.ACTIVE, recovery.recordFailure(tool.id, ToolRecovery.FailureReason.EXECUTION_FAILED))
    }

    @Test fun `sample mismatch marks third party tool stale immediately`() {
        val tool = activeThirdPartyTool()

        assertEquals(ToolRecovery.ExecutionState.STALE, recovery.recordFailure(tool.id, ToolRecovery.FailureReason.SAMPLE_MISMATCH))

        assertEquals(ToolRepository.STATUS_STALE, repository.get(tool.id)?.status)
        assertEquals("sample_mismatch", repository.recoveryReason(tool.id))
        assertTrue(File(tool.scriptPath).isFile)
    }

    @Test fun `built in tools and non-active tools cannot accrue runtime failures`() {
        val builtin = repository.create("builtin", listOf("txt"), "Read text", "builtin source", builtin = true)
        val pending = repository.create("pending", listOf("csv"), "Read csv", "candidate source", builtin = false)

        assertThrows(IllegalStateException::class.java) {
            recovery.recordFailure(builtin.id, ToolRecovery.FailureReason.EXECUTION_FAILED)
        }
        assertThrows(IllegalStateException::class.java) {
            recovery.recordFailure(pending.id, ToolRecovery.FailureReason.EXECUTION_FAILED)
        }
        assertEquals(ToolRepository.STATUS_NORMAL, repository.get(builtin.id)?.status)
        assertEquals(ToolRepository.STATUS_PENDING, repository.get(pending.id)?.status)
        assertFalse(repository.recoveryReason(builtin.id) != null)
    }

    @Test fun `concurrent stale state is a no-op while other inactive tools retain their errors`() {
        val stale = activeThirdPartyTool()
        repository.setStatus(stale.id, ToolRepository.STATUS_STALE)

        assertEquals(ToolRecovery.ExecutionState.STALE,
            recovery.recordSuccess(stale.id))
        assertEquals(ToolRecovery.ExecutionState.STALE,
            recovery.recordFailure(stale.id, ToolRecovery.FailureReason.EXECUTION_FAILED))
        assertEquals(0, repository.get(stale.id)?.failureCount)

        val pending = repository.create("pending", listOf("csv"), "Read csv", "source", builtin = false)
        assertThrows(IllegalStateException::class.java) { recovery.recordSuccess(pending.id) }
        assertThrows(IllegalStateException::class.java) {
            recovery.recordSuccess(Long.MAX_VALUE)
        }
        assertThrows(IllegalStateException::class.java) {
            recovery.recordFailure(pending.id, ToolRecovery.FailureReason.EXECUTION_FAILED)
        }
        assertThrows(IllegalStateException::class.java) {
            recovery.recordFailure(Long.MAX_VALUE, ToolRecovery.FailureReason.EXECUTION_FAILED)
        }
    }

    @Test fun `saving a manual repair retains the original until the replacement is explicitly approved`() {
        val predecessor = activeThirdPartyTool()
        recovery.recordFailure(predecessor.id, ToolRecovery.FailureReason.SAMPLE_MISMATCH)
        val repair = recovery.saveManualRepair(predecessor.id, "# repaired source")

        assertEquals(predecessor.id, repair.predecessorId)
        assertEquals(ToolRepository.STATUS_PENDING, repair.status)
        assertEquals(null, repository.approvalFor(repair.id))
        assertEquals(ToolRepository.STATUS_STALE, repository.get(predecessor.id)?.status)
        assertEquals("old source", File(predecessor.scriptPath).readText())
        assertTrue(repository.catalogDescriptions().isEmpty())

        val review = repository.reviewReplacement(repair.id)
        assertEquals("# repaired source", review.source)
        repository.approveReviewedReplacement(review, "reviewer", "2026-12-10T00:00:00Z")

        assertEquals(ToolRepository.STATUS_NORMAL, repository.get(repair.id)?.status)
        assertEquals(ToolRepository.STATUS_STALE, repository.get(predecessor.id)?.status)
        assertEquals("old source", File(predecessor.scriptPath).readText())
    }

    @Test fun `approval requires a fresh review if either source changes`() {
        val predecessor = activeThirdPartyTool()
        recovery.recordFailure(predecessor.id, ToolRecovery.FailureReason.SAMPLE_MISMATCH)
        val repair = recovery.saveManualRepair(predecessor.id, "# repaired source")

        val firstReview = repository.reviewReplacement(repair.id)
        assertEquals("old source", firstReview.predecessorSource)
        File(predecessor.scriptPath).writeText("# changed previous source")
        assertThrows(IllegalStateException::class.java) {
            repository.approveReviewedReplacement(firstReview, "reviewer", "2026-12-10T00:00:00Z")
        }

        val secondReview = repository.reviewReplacement(repair.id)
        File(repair.scriptPath).writeText("# changed replacement source")
        assertThrows(IllegalStateException::class.java) {
            repository.approveReviewedReplacement(secondReview, "reviewer", "2026-12-10T00:00:00Z")
        }
        assertEquals(ToolRepository.STATUS_PENDING, repository.get(repair.id)?.status)
        assertEquals(null, repository.approvalFor(repair.id))
    }

    @Test fun `manual repair rejects source outside the review size limit without saving a version`() {
        val predecessor = activeThirdPartyTool()
        recovery.recordFailure(predecessor.id, ToolRecovery.FailureReason.SAMPLE_MISMATCH)

        assertThrows(IllegalArgumentException::class.java) {
            recovery.saveManualRepair(predecessor.id, "中".repeat(24 * 1024))
        }
        assertEquals(listOf(predecessor.id), repository.listByLru().map { it.id })
        assertEquals("old source", File(predecessor.scriptPath).readText())
    }

    private fun activeThirdPartyTool(): ToolRepository.Tool = repository.create(
        "third-party parser", listOf("txt"), "Parse text", "old source", builtin = false,
    ).also { forceLegacyToolStatusForTest(helper.writableDatabase, it.id, ToolRepository.STATUS_NORMAL) }
}
