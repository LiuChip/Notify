package com.example.qqaihelper.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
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

@RunWith(AndroidJUnit4::class)
class CaptureRuleRepositoryTest {
    private lateinit var context: Context
    private lateinit var helper: ScheduleDbHelper
    private lateinit var prefs: android.content.SharedPreferences

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        helper = ScheduleDbHelper(context)
        prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }

    @After
    fun tearDown() {
        helper.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        prefs.edit().clear().commit()
    }

    @Test
    fun migratesLegacyRulesOnceAndPreservesExplicitDisabledAndEmptyConfigurations() {
        prefs.edit()
            .putString("monitored_packages", "com.example.enabled,com.example.empty")
            .putString(
                "filter_rules",
                "com.example.enabled|alpha,beta|AND\ncom.example.disabled|ignored|OR\ncom.example.empty||OR"
            )
            .commit()
        val repository = CaptureRuleRepository(context, helper)

        val migrated = repository.listAll()
        assertEquals(
            setOf("com.example.enabled", "com.example.disabled", "com.example.empty"),
            migrated.map { it.packageName }.toSet()
        )
        assertEquals(
            CaptureRule("com.example.enabled", true, listOf("alpha", "beta"), KeywordMode.AND, false, null),
            repository.get("com.example.enabled")
        )
        // A legacy rule outside the monitored allowlist remains stored but disabled.
        assertEquals(
            CaptureRule("com.example.disabled", false, listOf("ignored"), KeywordMode.OR, false, null),
            repository.get("com.example.disabled")
        )
        assertEquals(
            CaptureRule("com.example.empty", true, emptyList(), KeywordMode.OR, false, null),
            repository.get("com.example.empty")
        )

        repository.save(
            CaptureRule("com.example.enabled", false, listOf("edited"), KeywordMode.OR, true, "Keep this app's direct messages")
        )
        prefs.edit()
            .putString("monitored_packages", "com.example.late")
            .putString("filter_rules", "com.example.late|late|OR")
            .commit()
        val reopened = CaptureRuleRepository(context, helper)
        assertEquals(repository.get("com.example.enabled"), reopened.get("com.example.enabled"))
        assertNull(reopened.get("com.example.late"))
    }

    @Test
    fun migrationRunsOnlyOnceEvenWhenLegacyRuleTextIsReplaced() {
        prefs.edit()
            .putString("monitored_packages", "com.example.first")
            .putString("filter_rules", "com.example.first|one,two|OR")
            .commit()
        val repository = CaptureRuleRepository(context, helper)
        assertEquals(listOf("one", "two"), repository.get("com.example.first")?.keywords)

        repository.save(
            CaptureRule("com.example.first", true, emptyList(), KeywordMode.AND, true, "intentional empty keyword list")
        )
        prefs.edit()
            .putString("monitored_packages", "com.example.second")
            .putString("filter_rules", "com.example.second|three|AND")
            .commit()

        val reopened = CaptureRuleRepository(context, helper)
        assertEquals(emptyList<String>(), reopened.get("com.example.first")?.keywords)
        assertEquals(KeywordMode.AND, reopened.get("com.example.first")?.keywordMode)
        assertTrue(reopened.get("com.example.first")?.genericRuleEnabled == true)
        assertEquals("intentional empty keyword list", reopened.get("com.example.first")?.genericPrompt)
        assertNull(reopened.get("com.example.second"))
        assertEquals(1, reopened.listAll().size)
    }

    @Test
    fun legacyMatchingKeepsExactPackageNamesAndFirstDuplicateRuleWins() {
        prefs.edit()
            .putString("monitored_packages", " com.example.spaced,com.example.exact")
            .putString(
                "filter_rules",
                " com.example.spaced |trimmed|OR\ncom.example.exact|first|OR\ncom.example.exact|second|AND\ncom.example.delimited|before|OR|ignored"
            )
            .commit()
        val repository = CaptureRuleRepository(context, helper)

        assertTrue(repository.get(" com.example.spaced")?.enabled == true)
        assertNull(repository.get("com.example.spaced"))
        assertEquals(listOf("first"), repository.get("com.example.exact")?.keywords)
        assertEquals(KeywordMode.OR, repository.get("com.example.exact")?.keywordMode)
        // Legacy unlimited pipe splitting used the third field for mode and ignored later fields.
        assertEquals(listOf("before"), repository.get("com.example.delimited")?.keywords)
        assertEquals(KeywordMode.OR, repository.get("com.example.delimited")?.keywordMode)
    }

    @Test
    fun replacingEnabledAppsPreservesExistingRuleDetailsAndLeavesLegacyPrefsAlone() {
        prefs.edit().putString("monitored_packages", "com.example.old").commit()
        val repository = CaptureRuleRepository(context, helper)
        val existing = CaptureRule("com.example.old", true, listOf("meeting"), KeywordMode.AND, true, "Keep meetings")
        repository.save(existing)

        repository.replaceEnabledPackages(setOf("com.example.new"))
        assertEquals(existing.copy(enabled = false), repository.get(existing.packageName))
        assertEquals(CaptureRule("com.example.new", true, emptyList(), KeywordMode.OR, false, null), repository.get("com.example.new"))
        assertEquals("com.example.old", prefs.getString("monitored_packages", null))

        repository.replaceEnabledPackages(setOf(existing.packageName))
        assertEquals(existing, repository.get(existing.packageName))
        assertFalse(repository.get("com.example.new")!!.enabled)
    }

    @Test
    fun blankLegacyKeywordFieldMigratesToEmptyListNotAccidentalEmptyStringWildcard() {
        prefs.edit()
            .putString("monitored_packages", "com.example.empty")
            .putString("filter_rules", "com.example.empty||OR")
            .commit()
        val repository = CaptureRuleRepository(context, helper)

        assertEquals(emptyList<String>(), repository.get("com.example.empty")?.keywords)
    }

    @Test
    fun backupRestoreRoundTripsMigrationMarkerAndPreventsReimportingChangedLegacyPreferences() {
        prefs.edit()
            .putString("monitored_packages", "com.example.original")
            .putString("filter_rules", "com.example.original|original|AND")
            .commit()
        val repository = CaptureRuleRepository(context, helper)
        val backup = ByteArrayOutputStream().also { SqliteBackup(context, helper).export(it) }.toByteArray()

        repository.save(CaptureRule("com.example.original", false, listOf("edited"), KeywordMode.OR, true, "edited prompt"))
        prefs.edit()
            .putString("monitored_packages", "com.example.changed")
            .putString("filter_rules", "com.example.changed|changed|OR")
            .commit()
        SqliteBackup(context, helper).restore(ByteArrayInputStream(backup))

        val restored = CaptureRuleRepository(context, helper)
        assertEquals(
            CaptureRule("com.example.original", true, listOf("original"), KeywordMode.AND, false, null),
            restored.get("com.example.original")
        )
        assertNull(restored.get("com.example.changed"))
    }

    @Test
    fun savesGenericOnlyFilterWithoutChangingCaptureStateOrCreatingMissingRule() {
        val repository = CaptureRuleRepository(context, helper)
        val existing = CaptureRule("com.example.one", false, listOf("old"), KeywordMode.AND, false, null)
        repository.save(existing)

        assertTrue(repository.updateFilters(existing.packageName, emptyList(), KeywordMode.OR, true, "Keep interviews"))
        assertEquals(existing.copy(keywords = emptyList(), keywordMode = KeywordMode.OR,
            genericRuleEnabled = true, genericPrompt = "Keep interviews"), repository.get(existing.packageName))
        assertFalse(repository.updateFilters("com.example.missing", emptyList(), KeywordMode.OR, false, null))
        assertNull(repository.get("com.example.missing"))
    }

    @Test
    fun weeklyStatsAggregatePerAppAndPreserveDisabledRuleHistory() {
        val rules = CaptureRuleRepository(context, helper)
        rules.replaceEnabledPackages(setOf("app.a", "app.b"))
        val stats = RuleStatsRepository(helper)
        val day = java.time.LocalDate.parse("2026-12-06")
        stats.record("app.a", day.minusDays(6), RuleStats(62, 62, 0, 0))
        stats.record("app.a", day, RuleStats(148, 0, 148, 18))
        stats.record("app.a", day, RuleStats(1, 1, 0, 0))
        stats.record("app.a", day.minusDays(7), RuleStats(40, 0, 0, 0))
        stats.record("app.a", day.plusDays(1), RuleStats(40, 0, 0, 0))
        stats.record("app.b", day, RuleStats(10, 0, 0, 0))
        rules.replaceEnabledPackages(setOf("app.b"))
        assertEquals(RuleStats(211, 63, 148, 18), stats.lastSevenDays("app.a", day))
        assertEquals(RuleStats(10, 0, 0, 0), stats.lastSevenDays("app.b", day))
        assertEquals(RuleStats(), stats.lastSevenDays("app.unknown", day))
    }

    @Test
    fun addingDisabledRulePreservesAnExistingConfigurationAndItsStats() {
        val repository = CaptureRuleRepository(context, helper)
        val stats = RuleStatsRepository(helper)
        val day = java.time.LocalDate.parse("2026-12-06")
        val existing = CaptureRule("com.example.existing", true, listOf("meeting"), KeywordMode.AND, true, "Keep meetings")
        repository.save(existing)
        val recorded = RuleStats(4, 3, 1, 1)
        stats.record(existing.packageName, day, recorded)

        repository.addDisabledIfAbsent(existing.packageName)
        repository.addDisabledIfAbsent("com.example.new")

        assertEquals(existing, repository.get(existing.packageName))
        assertEquals(recorded, stats.lastSevenDays(existing.packageName, day))
        assertEquals(
            CaptureRule("com.example.new", false, emptyList(), KeywordMode.OR, false, null),
            repository.get("com.example.new")
        )
    }

    @Test
    fun crudRoundTripsAllFieldsAndDeletesOnlyRequestedRule() {
        val repository = CaptureRuleRepository(context, helper)
        repository.save(CaptureRule("com.example.one", true, listOf("投票", "会议"), KeywordMode.AND, true, "保留含地点的通知"))
        repository.save(CaptureRule("com.example.two", false, emptyList(), KeywordMode.OR, false, null))

        assertEquals(CaptureRule("com.example.one", true, listOf("投票", "会议"), KeywordMode.AND, true, "保留含地点的通知"), repository.get("com.example.one"))
        assertFalse(requireNotNull(repository.get("com.example.two")).enabled)
        assertEquals(2, repository.listAll().size)

        repository.delete("com.example.one")
        assertNull(repository.get("com.example.one"))
        assertEquals(listOf("com.example.two"), repository.listAll().map { it.packageName })
    }
}
