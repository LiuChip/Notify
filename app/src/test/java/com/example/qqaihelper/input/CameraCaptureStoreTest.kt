package com.example.qqaihelper.input

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CameraCaptureStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun restoresPrivateCaptureByNameAndRemovesItOnDiscard() {
        val store = CameraCaptureStore(context)
        val capture = store.create()
        try {
            assertEquals("content", capture.uri.scheme)
            assertEquals("${context.packageName}.fileprovider", capture.uri.authority)
            val recreated = CameraCaptureStore(context)
            assertEquals(capture, recreated.restore(capture.name))
            context.contentResolver.openOutputStream(capture.uri)!!.use { it.write(byteArrayOf(1, 2, 3)) }
            assertArrayEquals(byteArrayOf(1, 2, 3), context.contentResolver.openInputStream(capture.uri)!!.use { it.readBytes() })
            recreated.discard(capture.name)
            assertNull(recreated.restore(capture.name))
        } finally {
            store.discard(capture.name)
        }
    }

    @Test
    fun rejectsNamesOutsideItsCaptureNamespace() {
        val store = CameraCaptureStore(context)
        assertNull(store.restore("../other.jpg"))
        assertNull(store.restore("plain.jpg"))
        store.discard("../other.jpg")
    }
}
