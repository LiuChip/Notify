package com.example.qqaihelper.data

import android.database.sqlite.SQLiteOpenHelper
import java.time.LocalDate

internal data class RuleStats(
    val captured: Long = 0,
    val keywordHit: Long = 0,
    val genericJudged: Long = 0,
    val genericKept: Long = 0
)

internal class RuleStatsRepository(private val helper: SQLiteOpenHelper) {
    fun record(packageName: String, day: LocalDate, delta: RuleStats) {
        val db = helper.writableDatabase
        val dayKey = day.toString()
        db.beginTransactionNonExclusive()
        try {
            // INSERT OR IGNORE also works on the SQLite version shipped with API 26.
            // A rule deleted between dispatch and accounting must not be recreated.
            db.execSQL(
                "INSERT OR IGNORE INTO rule_stat (package_name, day) " +
                    "SELECT package_name, ? FROM capture_rule WHERE package_name = ?",
                arrayOf(dayKey, packageName)
            )
            db.execSQL(
                "UPDATE rule_stat SET captured = captured + ?, keyword_hit = keyword_hit + ?, " +
                    "generic_judged = generic_judged + ?, generic_kept = generic_kept + ? " +
                    "WHERE package_name = ? AND day = ?",
                arrayOf<Any>(delta.captured, delta.keywordHit, delta.genericJudged, delta.genericKept, packageName, dayKey)
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun lastSevenDays(packageName: String, today: LocalDate): RuleStats = helper.readableDatabase.rawQuery(
        "SELECT SUM(captured), SUM(keyword_hit), SUM(generic_judged), SUM(generic_kept) " +
            "FROM rule_stat WHERE package_name = ? AND day BETWEEN ? AND ?",
        arrayOf(packageName, today.minusDays(6).toString(), today.toString())
    ).use { cursor ->
        if (!cursor.moveToFirst() || cursor.isNull(0)) RuleStats()
        else RuleStats(cursor.getLong(0), cursor.getLong(1), cursor.getLong(2), cursor.getLong(3))
    }
}
