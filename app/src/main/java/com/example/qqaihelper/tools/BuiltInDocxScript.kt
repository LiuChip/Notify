package com.example.qqaihelper.tools

import android.content.res.AssetManager
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Publishes the APK's fixed converter into an app-private directory. */
internal class BuiltInDocxScript(private val root: File, private val assets: AssetManager) {
    fun install(format: DocumentFormat = DocumentFormat.DOCX): File {
        val directory = Files.createDirectories(root.toPath())
        val script = directory.resolve(format.scriptName)
        val staging = Files.createTempFile(directory, "${format.extension}-", ".tmp")
        try {
            assets.open("tools/${format.scriptName}").use { input ->
                Files.copy(input, staging, REPLACE_EXISTING)
            }
            Files.move(staging, script, ATOMIC_MOVE, REPLACE_EXISTING)
            return script.toFile()
        } finally {
            Files.deleteIfExists(staging)
        }
    }
}
