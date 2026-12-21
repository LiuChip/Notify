package com.example.qqaihelper.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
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
class ProfileRepositoryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var helper: ScheduleDbHelper
    private lateinit var repository: ProfileRepository
    private val now = 1_800_000_000_000L

    @Before fun setUp() {
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        helper = ScheduleDbHelper(context)
        repository = ProfileRepository(helper)
    }

    @After fun tearDown() {
        helper.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun categoriesAndStructuredFieldsArePersistedAndEditsRefreshLastUpdated() {
        val id = repository.insert(
            "Undergraduate student", 1.0, "user-confirmed", null, now,
            category = "identity", profileKey = "student_status", description = "Currently enrolled"
        )

        val original = repository.listForManagement(now).single()
        assertEquals("identity", original.category)
        assertEquals("student_status", original.profileKey)
        assertEquals("Currently enrolled", original.description)
        assertEquals(now, original.updatedAt)

        assertEquals(id, repository.upsertUserFact(
            id, "Graduate student", 1.0, "user-confirmed", null, now + 5_000,
            category = "identity", profileKey = "student_status", description = "Enrolled in a graduate program"
        ))
        val edited = repository.listForManagement(now + 5_000).single()
        assertEquals("Graduate student", edited.fact)
        assertEquals(now, edited.createdAt)
        assertEquals(now + 5_000, edited.updatedAt)
        assertEquals("Enrolled in a graduate program", edited.description)
    }

    @Test fun notificationEligibilityGetsAudienceFactsButNotUnrelatedPreferences() {
        val identity = repository.insert(
            "I am an undergraduate student", 1.0, "user-confirmed", null, now,
            category = "identity", profileKey = "student_status"
        )
        val location = repository.insert(
            "Usually at North Campus", 1.0, "user-confirmed", null, now,
            category = "location", profileKey = "campus"
        )
        val reminders = repository.insert(
            "Prefer reminders one day before", 1.0, "user-confirmed", null, now,
            category = "reminder_preferences", profileKey = "advance_notice"
        )

        val eligibility = repository.queryRelevant(30, now, InputSource.NOTIFICATION, "仅限已报名学生参加")
        assertEquals(listOf(identity), eligibility.map { it.id })

        val reminderTask = repository.queryRelevant(30, now, InputSource.TEXT, "请提前一天提醒我提交报名")
        assertTrue(reminderTask.any { it.id == reminders })
        assertFalse(reminderTask.any { it.id == location })
    }

    @Test fun pendingAndDeletedFactsNeverEnterPrompts() {
        val pending = repository.propose(
            "Possible event organizer", 0.6, "model-inference", null, now,
            category = "responsibility", profileKey = "role"
        )
        val active = repository.insert("Student", 1.0, "user-confirmed", null, now, category = "identity")

        assertTrue(repository.queryRelevant(30, now, InputSource.NOTIFICATION, "学生报名截止").none { it.id == pending })
        assertTrue(repository.delete(active))
        assertTrue(repository.queryRelevant(30, now, InputSource.NOTIFICATION, "学生报名截止").isEmpty())
        assertNull(repository.listForManagement(now).singleOrNull { it.id == active })
    }

    @Test fun versionTwelveProfileRowsGainLastUpdatedWithoutLosingTheirCategory() {
        val databaseName = "notify-profile-v12-test.db"
        context.deleteDatabase(databaseName)
        val legacyHelper = ScheduleDbHelper(context, databaseName)
        val legacy = context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null)
        legacyHelper.createSchema(legacy, ScheduleDbHelper.DATABASE_VERSION)
        legacy.execSQL("DROP INDEX profile_category_key")
        legacy.execSQL("ALTER TABLE profile RENAME TO profile_new")
        legacy.execSQL("""CREATE TABLE profile (
            id INTEGER PRIMARY KEY AUTOINCREMENT, fact TEXT NOT NULL, category TEXT NOT NULL DEFAULT 'general',
            profile_key TEXT, description TEXT, confidence REAL NOT NULL DEFAULT 1.0, source TEXT,
            last_used TEXT, use_count INTEGER NOT NULL DEFAULT 0, expires_at TEXT,
            status TEXT NOT NULL DEFAULT 'active', created_at TEXT NOT NULL)""")
        legacy.execSQL(
            "INSERT INTO profile(id,fact,category,profile_key,description,source,status,created_at) VALUES(1,?,?,?,?,?,'active',?)",
            arrayOf("Current student", "identity", "student_status", "Enrolled", "user-confirmed", ScheduleTime.iso(now))
        )
        legacy.execSQL("DROP TABLE profile_new")
        legacy.version = 12
        legacy.close()
        legacyHelper.close()

        val upgraded = ScheduleDbHelper(context, databaseName)
        try {
            val entry = ProfileRepository(upgraded).listForManagement(now).single()
            assertEquals("identity", entry.category)
            assertEquals("student_status", entry.profileKey)
            assertEquals("Enrolled", entry.description)
            assertEquals(now, entry.createdAt)
            assertEquals(now, entry.updatedAt)
        } finally {
            upgraded.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test fun categoryAndKeyValueProfileEntriesSurviveFullBackupRestore() {
        val id = repository.insert(
            "Registered for the spring term", 1.0, "user-confirmed", null, now,
            category = "registration", profileKey = "semester", description = "Spring 2027"
        )
        val backup = SqliteBackup(context, helper)
        val archive = ByteArrayOutputStream().also(backup::export).toByteArray()
        assertTrue(repository.delete(id))

        backup.restore(ByteArrayInputStream(archive))

        val restored = repository.listForManagement(now).single()
        assertEquals("registration", restored.category)
        assertEquals("semester", restored.profileKey)
        assertEquals("Spring 2027", restored.description)
        assertEquals("Registered for the spring term", restored.fact)
        assertEquals(now, restored.updatedAt)
    }
}
