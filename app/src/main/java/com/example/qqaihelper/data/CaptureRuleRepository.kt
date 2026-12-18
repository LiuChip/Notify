package com.example.qqaihelper.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray

/** Keyword matching mode for a [CaptureRule]. */
enum class KeywordMode {
    OR,
    AND;

    companion object {
        internal fun fromStorage(value: String): KeywordMode = when (value.lowercase()) {
            "and" -> AND
            else -> OR
        }
    }
}

/** Per-application notification capture configuration. */
data class CaptureRule(
    val packageName: String,
    val enabled: Boolean,
    val keywords: List<String>,
    val keywordMode: KeywordMode,
    val genericRuleEnabled: Boolean,
    val genericPrompt: String?
)

/**
 * Durable, package-scoped access to capture rules.
 *
 * The first repository operation imports the legacy `monitored_packages` and `filter_rules`
 * preferences in the same SQLite transaction as a migration marker. The marker is an
 * intentionally reserved row in `profile` because adding schema would invalidate the existing
 * backup schema contract. `profile` is application-owned, independent of capture-rule state, and
 * consumers filter it by `status = 'active'`; the marker has a reserved source and inactive status.
 *
 * Legacy preference values are read but never written back. A package with a stored legacy rule
 * is imported even when it is not in the monitored list, with `enabled = false`, so its filters
 * are preserved without accidentally enabling capture. A monitored package with no legacy rule
 * gets an enabled, empty rule. The independent global service switch is not migrated here.
 */
class CaptureRuleRepository(
    context: Context,
    private val helper: SQLiteOpenHelper
) {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    init {
        migrateLegacyIfNeeded()
    }

    /** Return the stored rule for [packageName], or null for an unknown app. */
    fun get(packageName: String): CaptureRule? {
        val db = helper.readableDatabase
        return db.query(
            TABLE, RULE_COLUMNS, "$COLUMN_PACKAGE = ?", arrayOf(packageName), null, null, null, "1"
        ).use { cursor -> if (cursor.moveToFirst()) cursor.toRule() else null }
    }

    /** Return all rules sorted by package name for stable UI and tests. */
    fun listAll(): List<CaptureRule> {
        val db = helper.readableDatabase
        return db.query(TABLE, RULE_COLUMNS, null, null, null, null, "$COLUMN_PACKAGE COLLATE NOCASE ASC").use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.toRule()) }
        }
    }

    /** Insert or update a rule; an edit never replaces the row and cascades away rule statistics. */
    fun save(rule: CaptureRule) {
        require(rule.packageName.isNotBlank()) { "Package name must not be blank" }
        val values = rule.toContentValues()
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val updated = db.update(TABLE, values, "$COLUMN_PACKAGE = ?", arrayOf(rule.packageName))
            if (updated == 0) db.insertOrThrow(TABLE, null, values)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Add an empty, disabled rule only if another writer has not already configured the app. */
    fun addDisabledIfAbsent(packageName: String) {
        require(packageName.isNotBlank()) { "Package name must not be blank" }
        val rule = CaptureRule(packageName, false, emptyList(), KeywordMode.OR, false, null)
        insertIfAbsent(helper.writableDatabase, rule)
    }

    /** Change capture enablement for an existing rule while preserving its filters. */
    fun setEnabled(packageName: String, enabled: Boolean) {
        val values = ContentValues().apply { put(COLUMN_ENABLED, if (enabled) 1 else 0) }
        helper.writableDatabase.update(TABLE, values, "$COLUMN_PACKAGE = ?", arrayOf(packageName))
    }

    /** Update both filter stages atomically without changing the capture allowlist. */
    fun updateFilters(
        packageName: String,
        keywords: List<String>,
        mode: KeywordMode,
        genericEnabled: Boolean,
        genericPrompt: String?
    ): Boolean {
        val values = ContentValues().apply {
            put(COLUMN_KEYWORDS, JSONArray(keywords).toString())
            put(COLUMN_MODE, if (mode == KeywordMode.AND) "and" else "or")
            put(COLUMN_GENERIC_ENABLED, if (genericEnabled) 1 else 0)
            put(COLUMN_GENERIC_PROMPT, genericPrompt)
        }
        return helper.writableDatabase.update(TABLE, values, "$COLUMN_PACKAGE = ?", arrayOf(packageName)) != 0
    }

    /** Update the capture allowlist without replacing the rules or their statistics. */
    fun replaceEnabledPackages(packageNames: Set<String>) {
        require(packageNames.none { it.isBlank() }) { "Package name must not be blank" }
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            db.update(TABLE, ContentValues().apply { put("enabled", 0) }, "enabled = 1", null)
            for (packageName in packageNames) {
                val enabled = ContentValues().apply { put("enabled", 1) }
                if (db.update(TABLE, enabled, "$COLUMN_PACKAGE = ?", arrayOf(packageName)) == 0) {
                    val rule = CaptureRule(packageName, true, emptyList(), KeywordMode.OR, false, null)
                    db.insertOrThrow(TABLE, null, rule.toContentValues())
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Delete a rule and its dependent statistics via the table's declared foreign key. */
    fun delete(packageName: String) {
        helper.writableDatabase.delete(TABLE, "$COLUMN_PACKAGE = ?", arrayOf(packageName))
    }

    /**
     * Explicit hook for the cold-start owner; safe to call repeatedly and after restore.
     * A DB-local marker (rather than a preference marker) makes import and rule rows atomic.
     */
    fun migrateLegacyIfNeeded() {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val alreadyMigrated = db.rawQuery(
                "SELECT 1 FROM profile WHERE source = ? LIMIT 1", arrayOf(MIGRATION_SOURCE)
            ).use { it.moveToFirst() }
            if (!alreadyMigrated) {
                // Preserve the old listener's exact package matching: split on commas but do not trim.
                val monitored = preferences.getString(KEY_MONITORED_PACKAGES, "")
                    .orEmpty()
                    .split(',')
                    .filter(String::isNotEmpty)
                    .toSet()
                val rules = parseLegacyRules(preferences.getString(KEY_FILTER_RULES, "").orEmpty())
                val packageNames = (monitored + rules.keys).toSortedSet()
                for (packageName in packageNames) {
                    val legacy = rules[packageName]
                    val captureRule = CaptureRule(
                        packageName = packageName,
                        enabled = packageName in monitored,
                        keywords = legacy?.keywords.orEmpty(),
                        keywordMode = legacy?.mode ?: KeywordMode.OR,
                        genericRuleEnabled = false,
                        genericPrompt = null
                    )
                    insertIfAbsent(db, captureRule)
                }
                db.insertOrThrow(
                    PROFILE_TABLE,
                    null,
                    ContentValues().apply {
                        put("fact", MIGRATION_FACT)
                        put("confidence", 1.0)
                        put("source", MIGRATION_SOURCE)
                        put("status", "inactive")
                        put("created_at", MIGRATION_TIMESTAMP)
                    }
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun insertIfAbsent(db: android.database.sqlite.SQLiteDatabase, rule: CaptureRule) {
        db.insertWithOnConflict(TABLE, null, rule.toContentValues(), android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE)
    }

    private data class LegacyRule(val keywords: List<String>, val mode: KeywordMode)

    private fun parseLegacyRules(serialized: String): Map<String, LegacyRule> {
        val parsed = linkedMapOf<String, LegacyRule>()
        serialized.lineSequence().forEach { line ->
            // Match MessageFilter's old unlimited split and exact package-name comparison.
            val parts = line.split('|')
            if (parts.size < 3) return@forEach
            val packageName = parts[0]
            if (packageName.isEmpty()) return@forEach
            // The new pipeline treats an empty keyword list as no keyword match, not as a legacy
            // empty-string wildcard; discard blank tokens while keeping non-blank token order.
            val keywords = parts[1].split(',').map(String::trim).filter(String::isNotEmpty)
            val mode = KeywordMode.fromStorage(parts[2].trim())
            // Preserve the first matching legacy rule, as MessageFilter did.
            parsed.putIfAbsent(packageName, LegacyRule(keywords, mode))
        }
        return parsed
    }

    private fun CaptureRule.toContentValues() = ContentValues().apply {
        put(COLUMN_PACKAGE, packageName)
        put(COLUMN_ENABLED, if (enabled) 1 else 0)
        put(COLUMN_KEYWORDS, JSONArray(keywords).toString())
        put(COLUMN_MODE, if (keywordMode == KeywordMode.AND) "and" else "or")
        put(COLUMN_GENERIC_ENABLED, if (genericRuleEnabled) 1 else 0)
        put(COLUMN_GENERIC_PROMPT, genericPrompt)
    }

    private fun Cursor.toRule(): CaptureRule = CaptureRule(
        packageName = getString(getColumnIndexOrThrow(COLUMN_PACKAGE)),
        enabled = getInt(getColumnIndexOrThrow(COLUMN_ENABLED)) != 0,
        keywords = JSONArray(getString(getColumnIndexOrThrow(COLUMN_KEYWORDS))).let { array ->
            buildList { for (index in 0 until array.length()) add(array.getString(index)) }
        },
        keywordMode = KeywordMode.fromStorage(getString(getColumnIndexOrThrow(COLUMN_MODE))),
        genericRuleEnabled = getInt(getColumnIndexOrThrow(COLUMN_GENERIC_ENABLED)) != 0,
        genericPrompt = getString(getColumnIndexOrThrow(COLUMN_GENERIC_PROMPT))
    )

    private companion object {
        const val TABLE = "capture_rule"
        const val PROFILE_TABLE = "profile"
        const val PREFERENCES_NAME = "app_settings"
        const val KEY_MONITORED_PACKAGES = "monitored_packages"
        const val KEY_FILTER_RULES = "filter_rules"
        const val COLUMN_PACKAGE = "package_name"
        const val COLUMN_ENABLED = "enabled"
        const val COLUMN_KEYWORDS = "keywords_json"
        const val COLUMN_MODE = "keyword_mode"
        const val COLUMN_GENERIC_ENABLED = "generic_enabled"
        const val COLUMN_GENERIC_PROMPT = "generic_prompt"
        const val MIGRATION_SOURCE = "internal:capture-rule-migration-v1"
        const val MIGRATION_FACT = "Legacy capture configuration imported"
        const val MIGRATION_TIMESTAMP = "1970-01-01T00:00:00Z"
        val RULE_COLUMNS = arrayOf(
            COLUMN_PACKAGE, COLUMN_ENABLED, COLUMN_KEYWORDS, COLUMN_MODE, COLUMN_GENERIC_ENABLED, COLUMN_GENERIC_PROMPT
        )
    }
}
