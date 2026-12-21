package com.example.qqaihelper.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.BootReceiver
import com.example.qqaihelper.DataExporter
import com.example.qqaihelper.DataImporter
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.reminder.ReminderReceiver
import com.example.qqaihelper.reminder.ReminderScheduler
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Real URI adapters and alarm identities, without rebooting or invoking a system picker. */
class BackupAndBootDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scheduler by lazy { ReminderScheduler(context) }
    private val graph by lazy { HomeActivity.graphFor(context) }
    private val created = mutableListOf<Long>()

    @Before fun prepare() {
        assumeTrue(context.packageName == "com.github.liuchip.notify.automation")
        resetDatabase()
    }

    @After fun cleanup() {
        if (context.packageName != "com.github.liuchip.notify.automation") return
        created.forEach(scheduler::cancel)
        resetDatabase()
    }

    private fun resetDatabase() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun privateUriRoundTripReplacesAlarmsAndIsRepeatable() {
        val original = task("导出前")
        val fixtures = File(context.filesDir, "qa-fixtures").apply { mkdirs() }
        val archive = File.createTempFile("qa-backup-", ".zip", fixtures)
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", archive)
            assertTrue(DataExporter.export(context, uri))
            assertTrue(archive.length() > 0)
            graph.items.setDone(original, true, graph.clock.now())
            scheduler.reconcile(original)
            assertNull(alarm(original))
            val added = task("导出后")
            repeat(2) {
                assertTrue(DataImporter.restoreSqliteBackup(context, uri))
                assertEquals(listOf(original), graph.items.queryEffective(graph.clock.now()).map { it.id })
                assertNull(graph.items.get(added))
                assertNull(alarm(added))
                assertNotNull(alarm(original))
            }
        } finally {
            archive.delete()
        }
    }

    @Test fun bootCallbackOnlyRebuildsOpenTaskAlarms() {
        val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        check(!prefs.getBoolean("keep_alive_enabled", false) && !prefs.getBoolean("pixel_window_enabled", false))
        val open = task("待办")
        val done = task("已完成")
        graph.items.setDone(done, true, graph.clock.now())
        created.forEach(scheduler::cancel)
        val receiver = BootReceiver()
        for (action in listOf(Intent.ACTION_TIME_CHANGED, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            scheduler.cancel(open)
            receiver.onReceive(context, Intent(action))
            val deadline = android.os.SystemClock.elapsedRealtime() + 5_000L
            while (alarm(open) == null && android.os.SystemClock.elapsedRealtime() < deadline) {
                android.os.SystemClock.sleep(50)
            }
            assertNotNull(action, alarm(open))
            assertNull(action, alarm(done))
        }
    }

    private fun task(title: String): Long {
        val now = graph.clock.now()
        val request = AnalysisRequest(InputSource.TEXT, title, null, null, null)
        val decision = Decision(Action.CREATE, null, 0.95, "QA", title,
            ScheduleTime.iso(now + TimeUnit.DAYS.toMillis(7L + created.size)), ItemType.TASK, null, null)
        val id = graph.decisionApplier.apply(request, decision, graph.items.queryEffective(now)).itemIds.single()
        created.add(id)
        assertNotNull(alarm(id))
        return id
    }

    private fun alarm(id: Long): PendingIntent? = PendingIntent.getBroadcast(
        context, id.hashCode(), Intent(context, ReminderReceiver::class.java)
            .setPackage(context.packageName).setAction(ReminderScheduler.ACTION_REMINDER)
            .setData(Uri.parse("notify://deadline/$id")),
        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
    )
}
