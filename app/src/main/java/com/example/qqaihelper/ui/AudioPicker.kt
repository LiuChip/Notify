package com.example.qqaihelper.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts

internal class AudioPicker : ActivityResultContract<Unit, Uri?>() {
    private val delegate = ActivityResultContracts.OpenDocument()
    override fun createIntent(context: Context, input: Unit): Intent =
        delegate.createIntent(context, arrayOf("audio/*"))
            .setType("audio/*").addCategory(Intent.CATEGORY_OPENABLE)
    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = delegate.parseResult(resultCode, intent)
}
