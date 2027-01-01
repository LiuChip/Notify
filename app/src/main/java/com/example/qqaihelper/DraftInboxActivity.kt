package com.example.qqaihelper

import android.os.Bundle
import com.example.qqaihelper.ui.DraftInboxFragment
import com.example.qqaihelper.ui.insetDataPage

/** Full-screen draft inbox reached from the schedule page, not a standalone bottom tab. */
class DraftInboxActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.schedule_drafts)
        setContentView(R.layout.activity_draft_inbox)
        findViewById<android.view.View>(R.id.draftInboxRoot).insetDataPage()
        findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.draftInboxToolbar)
            .setNavigationOnClickListener { finish() }
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.draftInboxContainer, DraftInboxFragment(), DraftInboxFragment::class.java.name)
                .commit()
        }
    }
}
