package com.example.qqaihelper.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import android.view.ContextThemeWrapper
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.ai.ImageEndpoint
import com.example.qqaihelper.ai.ImagePayload
import com.example.qqaihelper.ai.ImageRecognizer
import com.example.qqaihelper.input.CameraInputController
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class CameraImageInputTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val captureDir get() = File(context.cacheDir, "image-captures")
    private val captures get() = captureDir.listFiles().orEmpty().map { it.name }.toSet()

    @Before fun bindProvider() {
        val authority = "${context.packageName}.fileprovider"
        val info = requireNotNull(context.packageManager.resolveContentProvider(authority, PackageManager.GET_META_DATA))
        FileProvider().attachInfo(context, info)
    }

    @After fun closeGraph() = HomeActivity.resetGraphForTests()

    @Test fun cameraResultUsesSameTwoConfirmationsAndReleasesOriginal() {
        val camera = CameraInputController(context)
        val uri = camera.prepare()
        val name = requireNotNull(camera.pendingName)
        val original = File(captureDir, name)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var decoded = 0
        var recognized = 0
        val admitted = mutableListOf<String>()
        val endpoint = ImageEndpoint("https://camera.example.test:8443/v1", "private-key", "vision")
        try {
            context.contentResolver.openOutputStream(uri)!!.use { it.write(byteArrayOf(1, 2, 3)) }
            GalleryImageInput(
                context = ContextThemeWrapper(context, R.style.Theme_QQAIHelper),
                scope = scope,
                privateDirectory = folder.root,
                resolveEndpoint = { endpoint },
                openSource = context.contentResolver::openInputStream,
                preparePayload = {
                    decoded++
                    assertArrayEquals(byteArrayOf(1, 2, 3), it.readBytes())
                    ImagePayload("image/png", byteArrayOf(4))
                },
                recognizerFor = { bound ->
                    assertSame(endpoint, bound)
                    ImageRecognizer { recognized++; "recognized" }
                },
                submitText = { admitted += it; true },
                showFailure = { error("unexpected failure resource: $it") },
                openSettings = { error("unexpected settings request") },
                io = Dispatchers.Main.immediate,
            ).use { flow ->
                flow.selectCapture(requireNotNull(camera.complete(true)))
                idle()
                assertFalse(original.exists())
                val consent = requireNotNull(flow.dialog)
                assertTrue(consent.findViewById<TextView>(android.R.id.message)!!.text.contains(endpoint.displayDestination))
                assertEquals(0, decoded)
                assertEquals(0, recognized)
                consent.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                idle()
                assertEquals(1, decoded)
                assertEquals(1, recognized)
                assertTrue(admitted.isEmpty())
                val review = requireNotNull(flow.dialog)
                assertNotSame(consent, review)
                review.findViewById<EditText>(android.R.id.edit)!!.setText("reviewed camera text")
                review.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                idle()
                assertEquals(listOf("reviewed camera text"), admitted)
                assertTrue(folder.root.listFiles()!!.isEmpty())
            }
        } finally {
            scope.cancel()
            original.delete()
        }
    }

    @Test fun recreationPreservesOnlyThePendingCaptureAndCancellationDiscardsIt() {
        val baseline = captures
        Robolectric.buildActivity(CameraHost::class.java).setup().use { host ->
            val pending = launch(host.get())
            assertEquals(1, (captures - baseline).size)
            host.recreate()
            idle()
            assertEquals(1, (captures - baseline).size)
            assertFalse(cameraButton(host.get()).isEnabled)
            host.get().activityResultRegistry.dispatchResult(pending.requestCode, Activity.RESULT_CANCELED, null)
            idle()
            assertEquals(baseline, captures)
            assertTrue(cameraButton(host.get()).isEnabled)
        }
    }

    @Test fun removedFragmentDiscardsCaptureAndLateSuccessCannotConsumeReplacementCapture() {
        val baseline = captures
        Robolectric.buildActivity(CameraHost::class.java).setup().use { host ->
            val activity = host.get()
            val old = launch(activity)
            activity.supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, InputFragment()).commitNow()
            assertEquals(baseline, captures)
            val replacement = launch(activity)
            val replacementFiles = captures
            assertEquals(1, (replacementFiles - baseline).size)
            activity.activityResultRegistry.dispatchResult(old.requestCode, Activity.RESULT_OK, null)
            idle()
            assertEquals(replacementFiles, captures)
            assertFalse(cameraButton(activity).isEnabled)
            activity.activityResultRegistry.dispatchResult(replacement.requestCode, Activity.RESULT_CANCELED, null)
            idle()
            assertEquals(baseline, captures)
        }
    }

    private fun launch(activity: CameraHost): org.robolectric.shadows.ShadowActivity.IntentForResult {
        cameraButton(activity).performClick()
        val launched = requireNotNull(shadowOf(activity).nextStartedActivityForResult)
        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, launched.intent.action)
        @Suppress("DEPRECATION")
        val uri = launched.intent.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT)
        assertEquals("content", uri?.scheme)
        assertEquals("${context.packageName}.fileprovider", uri?.authority)
        assertEquals(uri, launched.intent.clipData?.getItemAt(0)?.uri)
        assertTrue(launched.intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        return launched
    }

    private fun cameraButton(activity: CameraHost) =
        activity.findViewById<android.view.View>(R.id.takeImageButton)!!

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    class CameraHost : AppCompatActivity() {
        override fun onCreate(savedInstanceState: android.os.Bundle?) {
            setTheme(R.style.Theme_QQAIHelper)
            super.onCreate(savedInstanceState)
            if (savedInstanceState == null) {
                supportFragmentManager.beginTransaction()
                    .add(android.R.id.content, InputFragment()).commitNow()
            }
        }
    }
}
