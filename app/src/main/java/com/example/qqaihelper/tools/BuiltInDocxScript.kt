package com.example.qqaihelper.tools

import android.content.res.AssetManager
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Publishes the APK's fixed converter into an app-private directory. */
internal class BuiltInDocxScript(private val root: File, private val assets: AssetManager) {
    fun install(format: DocumentFormat = DocumentFormat.DOCX): File =
        installPackagedScript(root, assets, format.scriptName)
}

internal fun installPackagedScript(root: File, assets: AssetManager, name: String): File {
    require(name.matches(Regex("[a-z][a-z0-9_]*\\.py")))
    val directory = Files.createDirectories(root.toPath())
    val script = directory.resolve(name)
    val staging = Files.createTempFile(directory, "script-", ".tmp")
    try {
        assets.open("tools/$name").use { input ->
            Files.copy(input, staging, REPLACE_EXISTING)
        }
        Files.move(staging, script, ATOMIC_MOVE, REPLACE_EXISTING)
        return script.toFile()
    } finally {
        Files.deleteIfExists(staging)
    }
}
