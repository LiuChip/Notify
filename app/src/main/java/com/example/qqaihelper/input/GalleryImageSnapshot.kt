package com.example.qqaihelper.input

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files

private const val GALLERY_SNAPSHOT_MAX_BYTES = 8 * 1024 * 1024

/**
 * Blocking, raw byte copy. Call off main with an existing app-private, non-shared directory.
 * Supply an opener for the selected URI (e.g. ContentResolver.openInputStream); this function
 * calls it at most once and owns the returned stream, including its close. No image decode.
 * [checkActive] throws on cancellation; it cannot interrupt a provider's blocking open/read.
 * The caller owns deletion of the returned file and must not mutate it after selection.
 */
internal fun snapshotGalleryImage(
    privateDirectory: File,
    checkActive: () -> Unit = {},
    openSource: () -> InputStream?,
): File {
    checkActive()
    val path = Files.createTempFile(privateDirectory.toPath(), "gallery-", ".snapshot")
    try {
        checkActive()
        val input = openSource() ?: throw IOException("Selected image is unavailable")
        input.use { source ->
            checkActive()
            Files.newOutputStream(path).use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var copied = 0
                while (copied < GALLERY_SNAPSHOT_MAX_BYTES) {
                    checkActive()
                    val count = source.read(buffer, 0, minOf(buffer.size, GALLERY_SNAPSHOT_MAX_BYTES - copied))
                    checkActive()
                    if (count < 0) break
                    if (count == 0) {
                        // Defend against nonconforming provider streams returning zero progress.
                        val byte = source.read()
                        checkActive()
                        if (byte < 0) break
                        output.write(byte)
                        copied++
                    } else {
                        output.write(buffer, 0, count)
                        copied += count
                    }
                }
                if (copied == 0) throw IOException("Selected image is empty")
                if (copied == GALLERY_SNAPSHOT_MAX_BYTES) {
                    checkActive()
                    val extra = source.read()
                    checkActive()
                    if (extra != -1) throw IOException("Selected image exceeds the byte limit")
                }
            }
        }
        checkActive()
        return path.toFile()
    } catch (failure: Throwable) {
        try {
            Files.deleteIfExists(path)
        } catch (cleanupFailure: Exception) {
            failure.addSuppressed(cleanupFailure)
        }
        throw failure
    }
}
