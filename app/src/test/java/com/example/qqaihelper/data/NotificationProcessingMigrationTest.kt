package com.example.qqaihelper.data

import android.content.Context
import android.database.DatabaseUtils
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotificationProcessingMigrationTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(DATABASE)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(DATABASE)
    }

    @Test
    fun versionThirteenUpgradeAddsCandidateCountAndPreservesProcessingRows() {
        val legacy = context.openOrCreateDatabase(DATABASE, Context.MODE_PRIVATE, null)
        ScheduleDbHelper(context, DATABASE).createSchema(legacy, 13)
        legacy.execSQL(
            """INSERT INTO notification_processing(
                id,source_app,source_sender,raw_content,status,created_at,updated_at
            ) VALUES('old-record','chat.app','Morgan','Keep this notice','SUCCEEDED',?,?)""",
            arrayOf("2027-01-01T00:00:00.000Z", "2027-01-01T00:00:00.000Z")
        )
        legacy.version = 13
        legacy.close()

        ScheduleDbHelper(context, DATABASE).use { upgradedHelper ->
            val db = upgradedHelper.writableDatabase
            assertEquals(14, db.version)
            val columns = db.rawQuery("PRAGMA table_info(notification_processing)", null).use { cursor ->
                buildSet {
                    val nameColumn = cursor.getColumnIndexOrThrow("name")
                    while (cursor.moveToNext()) add(cursor.getString(nameColumn))
                }
            }
            assertTrue("candidate_count" in columns)
            assertEquals(
                1L,
                DatabaseUtils.longForQuery(
                    db,
                    "SELECT candidate_count FROM notification_processing WHERE id='old-record'",
                    null
                )
            )
        }
    }

    private companion object {
        const val DATABASE = "notification-processing-migration-test.db"
    }
}
