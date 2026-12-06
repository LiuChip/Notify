package com.example.qqaihelper.tools

import android.content.DialogInterface
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.qqaihelper.HomeActivity
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DocxPreviewDialogTest {
    @Test fun displaysEmbeddedImageThumbnail() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            var dialog: androidx.appcompat.app.AlertDialog? = null
            lateinit var strip: android.widget.LinearLayout
            val added = java.util.concurrent.CountDownLatch(1)
            try {
                scenario.onActivity { activity ->
                    val directory = Files.createTempDirectory(activity.cacheDir.toPath(), "dialog-image-").toFile()
                    val image = directory.resolve("image-1.png")
                    image.outputStream().use { stream ->
                        val bitmap = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
                        bitmap.recycle()
                    }
                    val session = DocumentPreviewSession("content://test/docx", DocxPreview("Image", listOf(image), directory))
                    val previewDialog = showDocxPreviewDialog(activity, session) { error("Unexpected submission") }
                    dialog = previewDialog
                    strip = checkNotNull(previewDialog.findViewById(com.example.qqaihelper.R.id.docxPreviewImages))
                    assertEquals(0, strip.childCount)
                    strip.setOnHierarchyChangeListener(object : android.view.ViewGroup.OnHierarchyChangeListener {
                        override fun onChildViewAdded(parent: android.view.View, child: android.view.View) = added.countDown()
                        override fun onChildViewRemoved(parent: android.view.View, child: android.view.View) = Unit
                    })
                }
                assertTrue(added.await(5, java.util.concurrent.TimeUnit.SECONDS))
                scenario.onActivity {
                    assertEquals(1, strip.childCount)
                    assertTrue((strip.getChildAt(0) as android.widget.ImageView).drawable != null)
                }
            } finally {
                scenario.onActivity { dialog?.dismiss() }
            }
        }
    }

    @Test fun cancellationCleansPreviewWithoutSubmitting() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            var directory: java.io.File? = null
            val submitted = mutableListOf<ConfirmedDocument>()
            try {
                scenario.onActivity { activity ->
                    val workspace = Files.createTempDirectory(activity.cacheDir.toPath(), "dialog-cancel-").toFile()
                    directory = workspace
                    val session = DocumentPreviewSession("content://test/docx", DocxPreview("Original", emptyList(), workspace))
                    val dialog = showDocxPreviewDialog(activity, session, submitted::add)
                    dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
                }
                scenario.onActivity {
                    assertTrue(submitted.isEmpty())
                    assertFalse(checkNotNull(directory).exists())
                }
            } finally {
                directory?.deleteRecursively()
            }
        }
    }

    @Test fun requiresNonBlankEditedTextAndConfirmsOnce() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val directory = Files.createTempDirectory(activity.cacheDir.toPath(), "dialog-test-").toFile()
                val submitted = mutableListOf<ConfirmedDocument>()
                val session = DocumentPreviewSession("content://test/docx", DocxPreview("Original", emptyList(), directory))
                val dialog = showDocxPreviewDialog(activity, session, submitted::add)
                try {
                    val editor = dialog.findViewById<EditText>(com.example.qqaihelper.R.id.docxPreviewText)!!
                    assertEquals("Original", editor.text.toString())
                    val confirm = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
                    editor.setText("   ")
                    assertFalse(confirm.isEnabled)
                    editor.setText("Edited")
                    assertTrue(confirm.isEnabled)
                    confirm.performClick()
                    confirm.performClick()
                    assertEquals(listOf(ConfirmedDocument("Edited", "content://test/docx")), submitted)
                    assertFalse(directory.exists())
                } finally {
                    dialog.dismiss()
                    directory.deleteRecursively()
                }
            }
        }
    }
}
