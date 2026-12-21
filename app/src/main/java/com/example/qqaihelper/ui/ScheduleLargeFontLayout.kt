package com.example.qqaihelper.ui

import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import com.example.qqaihelper.R
import com.google.android.material.button.MaterialButton

/** Keeps the schedule page's primary actions readable at Android accessibility font sizes. */
internal object ScheduleLargeFontLayout {
    const val LARGE_FONT_SCALE = 1.15f

    fun apply(root: View, fontScale: Float) {
        if (fontScale < LARGE_FONT_SCALE) return

        val header = root.findViewById<LinearLayout>(R.id.scheduleHeader)
        header.orientation = LinearLayout.VERTICAL
        header.gravity = android.view.Gravity.START

        root.findViewById<LinearLayout>(R.id.scheduleHeading).updateLayout(
            width = ViewGroup.LayoutParams.MATCH_PARENT,
            weight = 0f
        )
        root.findViewById<LinearLayout>(R.id.scheduleTopActions).apply {
            updateLayout(
                width = ViewGroup.LayoutParams.MATCH_PARENT,
                weight = 0f,
                topMargin = root.resources.displayMetrics.density.times(8).toInt()
            )
            findViewById<MaterialButton>(R.id.scheduleDrafts).updateLayout(
                width = 0,
                weight = 1f
            )
            findViewById<MaterialButton>(R.id.scheduleCreateEvent).updateLayout(
                width = 0,
                weight = 1f
            )
        }

        root.findViewById<HorizontalScrollView>(R.id.scheduleAiActionScroll).apply {
            isHorizontalScrollBarEnabled = false
        }
        root.findViewById<LinearLayout>(R.id.scheduleAiActions).apply {
            updateLayout(width = ViewGroup.LayoutParams.WRAP_CONTENT, weight = 0f)
            orientation = LinearLayout.HORIZONTAL
            listOf(R.id.scheduleOrganize, R.id.scheduleSubtasks, R.id.scheduleUndoAi)
                .forEach { id ->
                    findViewById<MaterialButton>(id).apply {
                        updateLayout(
                            width = ViewGroup.LayoutParams.WRAP_CONTENT,
                            weight = 0f,
                            topMargin = 0,
                            startMargin = 0
                        )
                        isSingleLine = true
                        minHeight = (48 * root.resources.displayMetrics.density).toInt()
                    }
                }
        }
    }

    private fun View.updateLayout(
        width: Int,
        weight: Float,
        topMargin: Int? = null,
        startMargin: Int? = null
    ) {
        val params = layoutParams
        params.width = width
        params.height = ViewGroup.LayoutParams.WRAP_CONTENT
        if (params is LinearLayout.LayoutParams) {
            params.weight = weight
            topMargin?.let { params.topMargin = it }
            startMargin?.let { params.marginStart = it }
            if (startMargin != null) params.marginEnd = 0
        }
        layoutParams = params
    }
}
