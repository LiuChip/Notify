package com.example.qqaihelper

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LauncherIconTest {
    @Test fun artworkKeepsEqualMarginsAcrossLauncherSizesAndThemes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(R.mipmap.ic_notify_launcher, context.applicationInfo.icon)
        val icon = context.getDrawable(context.applicationInfo.icon) as AdaptiveIconDrawable
        checkMargins(requireNotNull(icon.foreground))
        checkMargins(requireNotNull(icon.monochrome))
    }

    private fun checkMargins(layer: Drawable) {
        val artwork = requireNotNull((layer as InsetDrawable).drawable)
        for (size in listOf(108, 432)) {
            layer.setBounds(0, 0, size, size)
            val inset = size / 20
            assertEquals(Rect(inset, inset, size - inset, size - inset), artwork.bounds)
        }
    }
}
