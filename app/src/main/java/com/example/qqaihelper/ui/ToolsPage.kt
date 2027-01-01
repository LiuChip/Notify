package com.example.qqaihelper.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.example.qqaihelper.R
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors

/** Scrollable full-screen surface shared by tool details, permissions, packages and source review. */
internal class ToolsPage(context: Context, title: String) : Dialog(context, R.style.Theme_QQAIHelper) {
    val body: LinearLayout
    val scroll: ScrollView
    val gap = context.resources.getDimensionPixelSize(R.dimen.notify_space_md)
    private val inset = context.resources.getDimensionPixelSize(R.dimen.notify_card_padding)

    init {
        val root = layoutInflater.inflate(R.layout.tools_page, null)
        setContentView(root)
        setTitle(title)
        root.findViewById<TextView>(R.id.toolsPageHeading).text = title
        ViewCompat.setAccessibilityHeading(root.findViewById(R.id.toolsPageHeading), true)
        root.findViewById<View>(R.id.toolsBack).setOnClickListener { cancel() }
        body = root.findViewById(R.id.toolsPageBody)
        scroll = root.findViewById(R.id.toolsPageScroll)
        window?.let {
            it.setLayout(MATCH_PARENT, MATCH_PARENT)
            WindowCompat.setDecorFitsSystemWindows(it, false)
            it.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    fun card(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.notify_card_surface)
        setPadding(inset, gap, inset, gap)
        body.addView(this, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = gap })
    }

    fun label(parent: LinearLayout, value: CharSequence, note: Boolean = false): TextView =
        TextView(context).apply {
            setTextAppearance(if (note) R.style.ToolsNote else R.style.ToolsLabel)
            text = value
            setTextColor(context.getColor(if (note) R.color.notify_muted else R.color.notify_ink))
            setPadding(0, gap / 3, 0, gap / 3)
            parent.addView(this)
        }

    fun heading(title: Int) = label(body, context.getString(title), note = true).apply {
        typeface = Typeface.DEFAULT_BOLD
        setPadding(gap / 2, gap, 0, gap / 2)
        ViewCompat.setAccessibilityHeading(this, true)
    }

    fun action(
        title: Int,
        primary: Boolean = false,
        destructive: Boolean = false,
        onClick: () -> Unit,
    ): MaterialButton {
        val button = if (primary) MaterialButton(context)
            else layoutInflater.inflate(R.layout.tools_text_action, body, false) as MaterialButton
        return button.apply {
            setText(title)
            textSize = 16f
            gravity = Gravity.CENTER
            minimumHeight = context.resources.getDimensionPixelSize(R.dimen.notify_settings_action_height)
            stateListAnimator = null
            elevation = 0f
            if (destructive) setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError))
            setOnClickListener { onClick() }
            body.addView(this, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }
}
