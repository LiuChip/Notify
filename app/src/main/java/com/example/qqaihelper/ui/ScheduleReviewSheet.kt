package com.example.qqaihelper.ui

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.example.qqaihelper.R
import com.example.qqaihelper.agent.ClockChange
import com.example.qqaihelper.agent.ScheduleReview
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Only explicit taps resolve an approval. Lifecycle dismissal leaves it pending for the next view. */
internal fun Fragment.showScheduleReview(review: ScheduleReview, decide: (Boolean) -> Unit): BottomSheetDialog {
    val dialog = BottomSheetDialog(requireContext())
    dialog.setContentView(R.layout.sheet_schedule_review)
    val rows = requireNotNull(dialog.findViewById<LinearLayout>(R.id.scheduleReviewRows))
    requireNotNull(dialog.findViewById<TextView>(R.id.scheduleReviewTitle)).apply {
        text = review.title
        ViewCompat.setAccessibilityHeading(this, true)
    }
    val day = review.sharedDate
    requireNotNull(dialog.findViewById<TextView>(R.id.scheduleReviewItem)).text = if (day == null) review.reference else {
        val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(resources.configuration.locales[0])
        getString(R.string.review_date, review.item, date.format(day))
    }
    for (change in review.changes) {
        val row = layoutInflater.inflate(R.layout.row_schedule_change, rows, false)
        rows.addView(row)
        if (day != null) {
            row.showClockChange(requireNotNull(change.clock))
            continue
        }
        row.findViewById<TextView>(R.id.changeLabel).text = change.label
        row.findViewById<TextView>(R.id.changePrevious).apply {
            isVisible = change.previous != null
            if (isVisible) text = getString(R.string.review_previous, change.previous)
        }
        row.findViewById<TextView>(R.id.changeValue).apply {
            if (change.previous == null) text = change.value else {
                text = getString(R.string.review_proposed, change.value)
                setTextColor(context.getColor(R.color.notify_action))
            }
        }
    }
    dialog.behavior.apply {
        maxHeight = (resources.displayMetrics.heightPixels * 0.9f).toInt()
        skipCollapsed = true
        state = BottomSheetBehavior.STATE_EXPANDED
    }
    requireNotNull(dialog.findViewById<View>(android.R.id.button1)).setOnClickListener { decide(true) }
    requireNotNull(dialog.findViewById<View>(android.R.id.button2)).setOnClickListener { decide(false) }
    dialog.setOnCancelListener { decide(false) }
    dialog.show()
    return dialog
}

private fun View.showClockChange(clock: ClockChange) {
    val minutes = clock.minutesBefore?.toInt()
    findViewById<TextView>(R.id.changeLabel).text = when {
        !clock.reminder -> context.getString(R.string.review_time)
        minutes == null -> context.getString(R.string.review_reminder)
        minutes == 0 -> context.getString(R.string.review_at_start)
        else -> resources.getQuantityString(R.plurals.review_early_minutes, minutes, minutes)
    }
    findViewById<TextView>(R.id.changePrevious).isVisible = false
    findViewById<TextView>(R.id.changeValue).apply {
        val oldColor = context.getColor(R.color.notify_muted)
        val newColor = context.getColor(R.color.notify_action)
        textSize = 21f
        typeface = android.graphics.Typeface.DEFAULT
        text = buildSpannedString {
            color(oldColor) { append("${clock.from}  →  ") }
            bold { color(newColor) { append(clock.to.toString()) } }
        }
        contentDescription = context.getString(R.string.review_clock_readout, clock.from, clock.to)
    }
    clock.note?.let { note ->
        findViewById<TextView>(R.id.changeNote).apply {
            isVisible = true
            text = note
        }
    }
}
