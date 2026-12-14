package com.example.qqaihelper.ui

import android.os.Bundle
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.R
import com.google.android.material.appbar.MaterialToolbar

/** Secondary entry point for the established audio, image and document input workflows. */
class ManualInputActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_manual_input)
        findViewById<MaterialToolbar>(R.id.manualInputToolbar).setNavigationOnClickListener { finish() }
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.manualInputContainer, InputFragment(), InputFragment::class.java.name)
                .commit()
        }
    }
}
