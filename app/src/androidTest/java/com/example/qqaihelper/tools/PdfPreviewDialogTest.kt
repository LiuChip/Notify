package com.example.qqaihelper.tools

import android.content.DialogInterface
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PdfPreviewDialogTest {
    @Test fun editsSurvivePageNavigationAcrossChunksAndConfirmation() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            lateinit var workspace: File
            lateinit var session: DocumentPreviewSession
            lateinit var dialog: AlertDialog
            val confirmed = mutableListOf<ConfirmedPdfPreview>()
            scenario.onActivity { activity ->
                workspace = Files.createTempDirectory(activity.cacheDir.toPath(), "pdf-preview-").toFile()
                val first = File(workspace, "chunk-0001.json").apply { writeText("fixture") }
                val last = File(workspace, "chunk-0002.json").apply { writeText("fixture") }
                session = DocumentPreviewSession("content://test/pdf", DocxPreview("Flat", emptyList(), workspace, listOf(
                    PdfChunk(1, 1, 2, first, "First\n\nParagraph\n\n", listOf("First\n\nParagraph", "")),
                    PdfChunk(2, 3, 3, last, "Last", listOf("Last"))
                )))
                dialog = showPdfPreviewDialog(activity, session, confirmed::add)
            }
            try {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { activity ->
                    val editor = checkNotNull(dialog.findViewById<EditText>(R.id.pdfPreviewText))
                    val indicator = checkNotNull(dialog.findViewById<TextView>(R.id.pdfPreviewPosition))
                    val previous = checkNotNull(dialog.findViewById<TextView>(R.id.pdfPreviewPrevious))
                    val next = checkNotNull(dialog.findViewById<TextView>(R.id.pdfPreviewNext))
                    assertFalse(previous.isEnabled)
                    assertEquals("First\n\nParagraph", editor.text.toString())
                    editor.setText("Edited first")
                    next.performClick()
                    assertEquals("", editor.text.toString())
                    next.performClick()
                    assertEquals(activity.getString(R.string.pdf_preview_position, 3, 3, 2, 2), indicator.text.toString())
                    assertEquals("Last", editor.text.toString())
                    assertFalse(next.isEnabled)
                    editor.setText("Edited last")
                    previous.performClick()
                    previous.performClick()
                    assertEquals("Edited first", editor.text.toString())
                    dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity {
                    assertEquals(listOf("Edited first", "", "Edited last"), confirmed.single().pages.map { it.text })
                    assertFalse(workspace.exists())
                }
            } finally {
                scenario.onActivity {
                    dialog.dismiss()
                    session.close()
                }
            }
        }
    }
}
