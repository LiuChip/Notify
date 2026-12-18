package com.example.qqaihelper

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView

/** Debug-only foreground surface with no database, permissions, or startup jobs. */
class ForegroundTestActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 18f
            setPadding(48, 48, 48, 48)
            text = intent.getStringExtra("progress")
        })
    }
}
