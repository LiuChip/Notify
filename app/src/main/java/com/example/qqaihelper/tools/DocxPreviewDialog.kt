package com.example.qqaihelper.tools

import android.content.Context
import android.content.DialogInterface
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import com.example.qqaihelper.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The dialog owns the preview until confirmation or dismissal. */
internal fun showDocxPreviewDialog(
    context: Context,
    session: DocumentPreviewSession,
    onConfirm: (ConfirmedDocument) -> Unit
): AlertDialog {
    val builder = MaterialAlertDialogBuilder(context)
    val content = LayoutInflater.from(builder.context).inflate(R.layout.dialog_docx_preview, null)
    val editor = content.findViewById<TextInputEditText>(R.id.docxPreviewText)
    editor.setText(session.markdown)
    val strip = content.findViewById<LinearLayout>(R.id.docxPreviewImages)
    val thumbnailSize = (96 * content.resources.displayMetrics.density).toInt()
    val dialog = builder.setTitle(R.string.docx_preview_title)
        .setView(content)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.docx_preview_confirm, null)
        .create()
    val thumbnails = CoroutineScope(Dispatchers.Main)
    dialog.setOnDismissListener {
        thumbnails.cancel()
        session.close()
    }
    dialog.show()
    thumbnails.launch {
        session.images.take(8).forEachIndexed { index, file ->
            val bitmap = withContext(Dispatchers.IO) { decodeThumbnail(file) } ?: return@forEachIndexed
            if (!dialog.isShowing) return@launch
            strip.addView(ImageView(strip.context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = context.getString(R.string.docx_preview_image, index + 1)
                setImageBitmap(bitmap)
            }, LinearLayout.LayoutParams(thumbnailSize, thumbnailSize))
            (strip.parent as View).visibility = View.VISIBLE
        }
    }
    val confirm = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
    confirm.isEnabled = !editor.text.isNullOrBlank()
    editor.doAfterTextChanged { confirm.isEnabled = !it.isNullOrBlank() }
    confirm.setOnClickListener {
        val document = session.confirm(editor.text.toString()) ?: return@setOnClickListener
        dialog.dismiss()
        onConfirm(document)
    }
    return dialog
}

private fun decodeThumbnail(file: File): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, options)
    val longestSide = maxOf(options.outWidth, options.outHeight)
    if (options.outWidth <= 0 || options.outHeight <= 0 || longestSide > 16_384) return null
    var sampleSize = 1
    while (longestSide / sampleSize > 256) sampleSize *= 2
    options.inSampleSize = sampleSize
    options.inJustDecodeBounds = false
    return BitmapFactory.decodeFile(file.absolutePath, options)
}
