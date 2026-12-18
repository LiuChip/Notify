package com.example.qqaihelper.tools

/** Test setup must use the same audited approval boundary as production. */
internal fun approvePendingToolForTest(repository: ToolRepository, id: Long) {
    ToolApprovalRepository(repository).let { approvals ->
        approvals.approve(approvals.review(id), "test-user", "2026-12-14T10:00:00Z")
    }
}

internal fun forceLegacyToolStatusForTest(
    database: android.database.sqlite.SQLiteDatabase,
    id: Long,
    status: String,
) {
    database.execSQL("UPDATE tool SET status=? WHERE id=?", arrayOf(status, id))
}
