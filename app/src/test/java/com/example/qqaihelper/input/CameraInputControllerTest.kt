package com.example.qqaihelper.input

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CameraInputControllerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = CameraCaptureStore(context)

    @Before
    fun bindProviderToThisSandbox() {
        val authority = "${context.packageName}.fileprovider"
        val info = requireNotNull(context.packageManager.resolveContentProvider(authority, PackageManager.GET_META_DATA))
        FileProvider().attachInfo(context, info)
    }

    @Test
    fun restoredCaptureCanBeConsumedOnlyOnce() {
        val controller = CameraInputController(context)
        val uri = controller.prepare()
        val name = requireNotNull(controller.pendingName)
        try {
            context.contentResolver.openOutputStream(uri)!!.use { it.write(42) }
            val restored = CameraInputController(context, name)
            val result = requireNotNull(restored.complete(true))
            assertEquals(uri, result.uri)
            assertNull(restored.pendingName)
            assertNull(restored.complete(true))
            assertTrue(store.restore(name) != null)
            result.close()
            assertNull(store.restore(name))
        } finally {
            store.discard(name)
        }
    }

    @Test
    fun cancellationAndEmptyResultsRemovePendingFile() {
        for (saved in listOf(false, true)) {
            val controller = CameraInputController(context)
            controller.prepare()
            val name = requireNotNull(controller.pendingName)
            try {
                assertNull(controller.complete(saved))
                assertNull(controller.pendingName)
                assertFalse(store.restore(name) != null)
            } finally {
                store.discard(name)
            }
        }
    }
}
