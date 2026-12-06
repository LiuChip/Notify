package com.example.qqaihelper.ui

import android.content.Intent
import android.view.View
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DocxPickerTest {
    @Test
    fun inputTabOpensSystemPickerForSupportedDocuments() {
        Robolectric.buildActivity(HomeActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.bottomNav)
                .selectedItemId = R.id.input
            activity.supportFragmentManager.executePendingTransactions()
            val button = requireNotNull(activity.findViewById<View>(R.id.pickDocxButton))
            assertTrue(button.performClick())
            val intent = requireNotNull(shadowOf(activity).nextStartedActivityForResult).intent
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
            assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
            assertEquals(
                setOf(
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/pdf",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                ),
                intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toSet()
            )
        }
    }
}
