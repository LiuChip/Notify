package com.example.qqaihelper.input

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID

internal class CameraCaptureStore(context: Context) {
    private val appContext = context.applicationContext
    private val directory = File(appContext.cacheDir, "image-captures")
    private val authority = "${appContext.packageName}.fileprovider"

    data class Capture(val name: String, val uri: Uri)

    fun create(): Capture {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Could not create image capture directory")
        }
        val file = File(directory, "capture-${UUID.randomUUID()}.jpg")
        if (!file.createNewFile()) throw IOException("Could not reserve image capture file")
        return try {
            capture(file)
        } catch (failure: RuntimeException) {
            file.delete()
            throw failure
        }
    }

    fun restore(name: String): Capture? = captureFile(name)?.let(::capture)

    fun restoreNonEmpty(name: String): Capture? =
        captureFile(name)?.takeIf { it.length() > 0L }?.let(::capture)

    fun discard(name: String) {
        captureFile(name)?.delete()
    }

    private fun captureFile(name: String): File? =
        name.takeIf(CAPTURE_NAME::matches)?.let { File(directory, it) }
            ?.takeIf { Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) }

    private fun capture(file: File): Capture =
        Capture(file.name, FileProvider.getUriForFile(appContext, authority, file))

    private companion object {
        val CAPTURE_NAME = Regex("capture-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.jpg")
    }
}
