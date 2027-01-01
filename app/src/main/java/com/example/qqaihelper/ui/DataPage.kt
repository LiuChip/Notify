package com.example.qqaihelper.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.R
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** A scrollable detail page with a single optional action kept above the navigation bar. */
internal class DataPage(private val activity: BaseActivity, titleRes: Int) {
    val body = column().apply {
        id = R.id.dataPageBody
        setPadding(dp(16), dp(8), dp(16), dp(16))
    }
    val scroll = ScrollView(activity).apply {
        addView(body)
        clipToPadding = false
    }
    private val root = column().apply {
        setBackgroundResource(R.color.notify_canvas)
        insetDataPage()
        val toolbar = activity.layoutInflater.inflate(R.layout.data_page_toolbar, this, false) as MaterialToolbar
        toolbar.findViewById<TextView>(R.id.dataPageTitle).setText(titleRes)
        toolbar.setNavigationOnClickListener { activity.finish() }
        addView(toolbar)
        addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    init {
        activity.setTitle(titleRes)
        activity.setContentView(root)
    }

    fun footer(view: View) {
        root.addView(view, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(16), dp(4), dp(16), dp(12))
        })
    }

    val errorColor: Int get() = MaterialColors.getColor(root, androidx.appcompat.R.attr.colorError)

    fun dp(size: Int) = (size * activity.resources.displayMetrics.density + 0.5f).toInt()

    fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    fun card() = column().apply {
        setBackgroundResource(R.drawable.notify_card_surface)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
    }

    fun label(value: CharSequence, heading: Boolean = false) = TextView(activity).apply {
        text = value
        textSize = if (heading) 16f else 14f
        setTextColor(context.getColor(if (heading) R.color.notify_ink else R.color.notify_muted))
        setPadding(0, dp(3), 0, dp(3))
        if (heading) {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            ViewCompat.setAccessibilityHeading(this, true)
        }
    }

    fun empty(message: Int) = card().apply {
        addView(label(context.getString(message)).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(20))
        })
    }

    fun button(label: Int, primary: Boolean = false, danger: Boolean = false, action: (() -> Unit)? = null) =
        MaterialButton(activity).apply {
            setText(label)
            setAllCaps(false)
            minHeight = dp(48)
            minWidth = 0
            textSize = if (primary) 16f else 14f
            setPadding(dp(8), dp(10), dp(8), dp(10))
            if (primary) {
                backgroundTintList = context.getColorStateList(R.color.notify_primary_fill)
                setTextColor(context.getColorStateList(R.color.notify_primary_ink))
            } else {
                backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
                setTextColor(if (danger) errorColor else context.getColor(R.color.notify_action))
            }
            if (action != null) setOnClickListener { action() }
        }

    fun actions(vararg buttons: MaterialButton) = column().apply {
        setPadding(0, dp(4), 0, 0)
        val available = resources.configuration.screenWidthDp - 64
        val needed = buttons.maxOf { it.paint.measureText(it.text.toString()) } + dp(24)
        if (needed * buttons.size <= dp(available)) orientation = LinearLayout.HORIZONTAL
        buttons.forEach { button ->
            if (orientation == LinearLayout.HORIZONTAL) addView(button, LinearLayout.LayoutParams(0, -2, 1f))
            else addView(button)
        }
    }
}

internal fun View.insetDataPage() {
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        insets
    }
}

internal fun formatDataTime(value: String, locale: Locale, allDay: Boolean = false): String {
    val format = if (allDay) DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        else DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    return runCatching {
        format.withLocale(locale).withZone(ZoneId.systemDefault()).format(Instant.parse(value))
    }.getOrDefault(value)
}
