package com.example.qqaihelper.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Bounded local call statistics. Missing provider usage stays unknown (NULL). */
class ModelUsageStore(private val helper: SQLiteOpenHelper) {
    data class Summary(
        val model: String,
        val purpose: String,
        val provider: String,
        val calls: Int,
        val successes: Int,
        val failures: Int,
        val totalTokens: Long?,
        val tokenReportedCalls: Int,
        val promptTokens: Long?,
        val promptReportedCalls: Int,
        val completionTokens: Long?,
        val completionReportedCalls: Int,
    )

    data class Filters(val models: List<String>, val purposes: List<String>)

    fun record(model: String, purpose: String, provider: String, success: Boolean, now: Long,
               promptTokens: Long? = null, completionTokens: Long? = null, totalTokens: Long? = null) {
        val values = ContentValues().apply {
            put("model", model.take(256).ifBlank { "未知模型" })
            put("purpose", purpose.take(64).ifBlank { "unknown" })
            put("provider", provider.take(32).ifBlank { "unknown" })
            put("success", if (success) 1 else 0)
            promptTokens?.takeIf { it in 0L..MAX_COUNTER }?.let { put("prompt_tokens", it) }
            completionTokens?.takeIf { it in 0L..MAX_COUNTER }?.let { put("completion_tokens", it) }
            totalTokens?.takeIf { it in 0L..MAX_COUNTER }?.let { put("total_tokens", it) }
            put("created_at", ScheduleTime.iso(now))
        }
        val db = helper.writableDatabase
        db.inTransaction {
            db.insertOrThrow("model_usage", null, values)
            db.trim(now)
        }
    }

    fun summaries(
        from: Long? = null,
        until: Long? = null,
        model: String? = null,
        purpose: String? = null,
    ): List<Summary> {
        val where = mutableListOf<String>()
        val args = mutableListOf<String>()
        from?.let { where += "created_at >= ?"; args += ScheduleTime.iso(it) }
        until?.let { where += "created_at < ?"; args += ScheduleTime.iso(it) }
        model?.takeIf(String::isNotBlank)?.let { where += "model = ?"; args += it }
        purpose?.takeIf(String::isNotBlank)?.let { where += "purpose = ?"; args += it }
        val sql = buildString {
            append("SELECT model,purpose,provider,COUNT(*),SUM(success),COUNT(*)-SUM(success),")
            append("SUM(total_tokens),COUNT(total_tokens),SUM(prompt_tokens),COUNT(prompt_tokens),")
            append("SUM(completion_tokens),COUNT(completion_tokens) FROM model_usage")
            if (where.isNotEmpty()) append(" WHERE ${where.joinToString(" AND ")}")
            append(" GROUP BY model,purpose,provider ORDER BY model,purpose,provider")
        }
        return helper.readableDatabase.rawQuery(sql, args.toTypedArray()).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(
                    Summary(
                        model = cursor.getString(0),
                        purpose = cursor.getString(1),
                        provider = cursor.getString(2),
                        calls = cursor.getInt(3),
                        successes = cursor.getInt(4),
                        failures = cursor.getInt(5),
                        totalTokens = if (cursor.isNull(6)) null else cursor.getLong(6),
                        tokenReportedCalls = cursor.getInt(7),
                        promptTokens = if (cursor.isNull(8)) null else cursor.getLong(8),
                        promptReportedCalls = cursor.getInt(9),
                        completionTokens = if (cursor.isNull(10)) null else cursor.getLong(10),
                        completionReportedCalls = cursor.getInt(11),
                    )
                )
            }
        }
    }

    fun filters(): Filters = Filters(
        models = distinctValues("model"),
        purposes = distinctValues("purpose"),
    )

    fun clear() { helper.writableDatabase.delete("model_usage", null, null) }

    private fun distinctValues(column: String): List<String> {
        require(column == "model" || column == "purpose")
        return helper.readableDatabase.rawQuery(
            "SELECT DISTINCT $column FROM model_usage ORDER BY $column COLLATE NOCASE", null
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
    }

    fun cleanup(now: Long) {
        val db = helper.writableDatabase
        db.inTransaction { db.trim(now) }
    }

    private fun SQLiteDatabase.trim(now: Long) {
        val cutoff = ScheduleTime.iso(now - 90L * 86_400_000L)
        delete("model_usage", "created_at < ?", arrayOf(cutoff))
        execSQL("DELETE FROM model_usage WHERE id <= (SELECT id FROM model_usage ORDER BY id DESC LIMIT 1 OFFSET $MAX_ROWS)")
    }

    private companion object {
        const val MAX_ROWS = 2_000
        const val MAX_COUNTER = Long.MAX_VALUE / MAX_ROWS
    }
}
