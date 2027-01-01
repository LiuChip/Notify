package com.example.qqaihelper

import android.content.Context
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeSystemInsetsTest {
    @Test fun keyboardAndSystemBarInsetsAreNeverAddedTwice() {
        val root = FrameLayout(ApplicationProvider.getApplicationContext<Context>())
        val nav = FrameLayout(root.context).apply { id = R.id.bottomNav }
        root.addView(nav)
        fun keyboard(height: Int) {
            HomeActivity.applySystemBarInsets(root, WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 96))
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, height)).build())
        }
        keyboard(590)
        assertEquals(590, root.paddingBottom)
        assertEquals(android.view.View.GONE, nav.visibility)
        keyboard(0)
        assertEquals(96, root.paddingBottom)
        assertEquals(android.view.View.VISIBLE, nav.visibility)
    }

    @Test fun activityRootAddsStatusAndNavigationBarSafeInsets() {
        val root = FrameLayout(ApplicationProvider.getApplicationContext<Context>())
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 72, 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 96))
            .build()

        HomeActivity.applySystemBarInsets(root, insets)

        assertEquals(72, root.paddingTop)
        assertEquals(96, root.paddingBottom)
    }
}
