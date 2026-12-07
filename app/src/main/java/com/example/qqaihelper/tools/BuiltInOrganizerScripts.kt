package com.example.qqaihelper.tools

import android.content.res.AssetManager
import java.io.File

/** Installs the fixed organizer scripts shipped in the APK. */
internal class BuiltInOrganizerScripts(private val root: File, private val assets: AssetManager) {
    fun install(): List<File> = scriptNames.map { installPackagedScript(root, assets, it) }

    private companion object {
        val scriptNames = listOf(
            "organize_list_events.py",
            "organize_list_items.py",
            "organize_effective_items.py",
            "organize_similar_items.py",
            "organize_create_event.py",
            "organize_begin_transaction.py",
            "organize_rollback_transaction.py",
            "organize_stage_operation.py",
            "organize_commit.py",
            "organize_undo.py",
            "organize_apply_operations.py",
            "organize_commit_guard.py",
            "organize_refresh_event.py",
            "organize_reminder_outbox.py"
        )
    }
}
