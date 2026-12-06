package com.example.qqaihelper.tools

import android.content.res.AssetManager
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Publishes the APK's fixed converter into an app-private directory. */
internal class BuiltInDocxScript(private val root: File, private val assets: AssetManager) {
    fun install(): File {
        val directory = Files.createDirectories(root.toPath())
        val script = directory.resolve("docx_to_markdown.py")
        val staging = Files.createTempFile(directory, "docx-", ".tmp")
        try {
            assets.open("tools/docx_to_markdown.py").use { input ->
                Files.copy(input, staging, REPLACE_EXISTING)
            }
            Files.move(staging, script, ATOMIC_MOVE, REPLACE_EXISTING)
            return script.toFile()
        } finally {
            Files.deleteIfExists(staging)
        }
    }
}
