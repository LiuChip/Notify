package com.example.qqaihelper.input

import android.graphics.Bitmap
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Exercises Android codecs and app-owned content URIs without opening another app. */
class ImageSnapshotDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun restoredCaptureCanBeSnapshottedAndBothOwnersReleaseFiles() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "snapshot-test-").toFile()
        val camera = CameraInputController(context)
        val uri = camera.prepare()
        val name = checkNotNull(camera.pendingName)
        val store = CameraCaptureStore(context)
        try {
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                checkNotNull(context.contentResolver.openOutputStream(uri)).use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it))
                }
            } finally {
                bitmap.recycle()
            }
            val snapshot = checkNotNull(CameraInputController(context, name).complete(true)).use { capture ->
                snapshotGalleryImage(root) { context.contentResolver.openInputStream(capture.uri) }
            }
            assertNull(store.restore(name))
            val payload = snapshot.inputStream().use { ImagePayloadPreparer().prepare(it) }
            assertEquals("image/jpeg", payload.mimeType)
            assertTrue(payload.bytes.isNotEmpty())
            assertTrue(snapshot.delete())
            assertTrue(root.listFiles().orEmpty().isEmpty())
        } finally {
            store.discard(name)
            root.deleteRecursively()
        }
    }

    @Test fun cancelledCaptureAndOversizedSelectionLeaveNoFilesAndCorruptDataFails() {
        val camera = CameraInputController(context)
        camera.prepare()
        val name = checkNotNull(camera.pendingName)
        assertNull(camera.complete(false))
        assertNull(CameraCaptureStore(context).restore(name))
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "oversize-test-").toFile()
        try {
            assertThrows(IOException::class.java) {
                snapshotGalleryImage(root) { ByteArray(8 * 1024 * 1024 + 1).inputStream() }
            }
            assertTrue(root.listFiles().orEmpty().isEmpty())
            assertThrows(ImagePayloadPreparationException::class.java) {
                ImagePayloadPreparer().prepare(byteArrayOf(-1, -40, -1).inputStream())
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
