package com.example.qqaihelper.data

import com.example.qqaihelper.ai.ImageModelSettings
import com.example.qqaihelper.ai.testCredentials
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.ZipInputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ImageModelBackupIsolationTest {
    @Test
    fun scheduleBackupOmitsImageConfigurationAndDoesNotReplaceNewLocalConfiguration() {
        val context = RuntimeEnvironment.getApplication()
        val imageSettings = ImageModelSettings(context, testCredentials())
        val imagePrefs = context.getSharedPreferences("image_model_settings", 0)
        val schedulePrefs = context.getSharedPreferences("app_settings", 0)
        val dbName = "image-backup-test-${UUID.randomUUID()}.db"
        val exportEndpoint = "https://image-backup-export-sentinel.example/v1/chat/completions"
        val exportKey = "image-backup-export-key-sentinel"
        val exportModel = "image-backup-export-model-sentinel"
        val sentinels = listOf(exportEndpoint, exportKey, exportModel)
        val helper = ScheduleDbHelper(context, dbName)
        try {
            assertTrue(imageSettings.saveExplicit(exportEndpoint, exportKey, exportModel))
            assertTrue(schedulePrefs.edit().putString("schedule_start", "09:30").commit())
            val backup = SqliteBackup(context, helper)
            val bytes = ByteArrayOutputStream().also(backup::export).toByteArray()
            val entries = mutableSetOf<String>()
            ZipInputStream(bytes.inputStream()).use { archive ->
                while (true) {
                    val entry = archive.nextEntry ?: break
                    assertTrue("Duplicate archive entry: ${entry.name}", entries.add(entry.name))
                    val data = archive.readBytes().toString(Charsets.ISO_8859_1)
                    sentinels.forEachIndexed { index, sentinel ->
                        assertFalse("Image sentinel ${index + 1} exported in ${entry.name}",
                            entry.name.contains(sentinel) || data.contains(sentinel))
                    }
                    if (entry.name == "prefs.json") {
                        val prefs = JSONObject(data)
                        assertEquals(setOf("schedule_start"), prefs.keys().asSequence().toSet())
                        assertEquals("09:30", prefs.getString("schedule_start"))
                    }
                }
            }
            assertEquals(setOf("manifest.json", "prefs.json", "schedule.db"), entries)

            assertTrue(imageSettings.saveExplicit("https://image-backup-local-sentinel.example/new-chat",
                "image-backup-local-key-sentinel", "image-backup-local-model-sentinel"))
            val localImageBeforeRestore = imagePrefs.all
            assertTrue(schedulePrefs.edit().putString("schedule_start", "10:15").commit())
            backup.restore(bytes.inputStream())
            assertEquals("09:30", schedulePrefs.getString("schedule_start", null))
            assertEquals(localImageBeforeRestore, imagePrefs.all)
        } finally {
            helper.close()
            context.deleteDatabase(dbName)
            imageSettings.saveInherit()
            schedulePrefs.edit().remove("schedule_start").commit()
        }
    }
}
