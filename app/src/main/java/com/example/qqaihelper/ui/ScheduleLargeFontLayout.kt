package com.example.qqaihelper.ui

/** Keep cards wide enough for dates and a readable title without shrinking text. */
internal object ScheduleLargeFontLayout {
    fun columns(widthDp: Int, fontScale: Float, priority: Boolean): Int =
        if (!priority && widthDp >= 350 && fontScale < 1.15f) 2 else 1
}
