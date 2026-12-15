package com.example.qqaihelper.ui

import android.os.Bundle
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.R
import com.google.android.material.appbar.MaterialToolbar

/** Secondary entry point for the established audio, image and document input workflows. */
class ManualInputActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_manual_input)
        val root = findViewById<View>(R.id.manualInputRoot)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            HomeActivity.applySystemBarInsets(view, insets)
            insets
        }
        ViewCompat.requestApplyInsets(root)
        findViewById<MaterialToolbar>(R.id.manualInputToolbar).setNavigationOnClickListener { finish() }
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.manualInputContainer, InputFragment(), InputFragment::class.java.name)
                .commit()
        }
    }
}
