package com.example.qqaihelper.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentManager
import com.example.qqaihelper.R
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton

/** Optional, task-oriented help. Actions use the same destinations as the live UI. */
class QuickStartSheet : BottomSheetDialogFragment(R.layout.sheet_quick_start) {
    private var expanded = R.id.guideTaskItem

    override fun onStart() {
        super.onStart()
        (requireDialog() as BottomSheetDialog).behavior.state = BottomSheetBehavior.STATE_EXPANDED
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(EXPANDED, expanded)
        super.onSaveInstanceState(outState)
    }

    private class Action(val id: Int, val label: String, val run: () -> Unit)
    private class Topic(
        val id: Int, val icon: Int, val title: Int, val body: String, vararg val actions: Action,
    )

    private fun topics(nav: BottomNavigationView): List<Topic> {
        fun settings(id: Int, link: SettingsLink) = Action(id, getString(link.title)) {
            startActivity(Intent(requireContext(), link.target))
        }
        fun tab(id: Int, destination: Int): Action {
            val label = requireNotNull(nav.menu.findItem(destination)).title
            return Action(id, getString(R.string.guide_open_tab, label)) {
                dismiss()
                nav.selectedItemId = destination
            }
        }
        return listOf(
            Topic(R.id.guideTaskItem, R.drawable.ic_calendar, R.string.guide_create_title,
                getString(R.string.guide_create_body, getString(R.string.item_edit_save),
                    getString(R.string.tab_today), getString(R.string.home_all), getString(R.string.tab_schedule)),
                Action(R.id.guideCreateAction, getString(R.string.quick_item_heading)) {
                    QuickItemSheet.show(childFragmentManager, null, null)
                }),
            Topic(R.id.guideTaskReminders, R.drawable.ic_home_notice, R.string.guide_reminders_title,
                getString(R.string.guide_reminders_body, getString(SettingsLink.PERMISSIONS.title),
                    getString(R.string.permission_notification_label), getString(R.string.permission_alarm_label)),
                settings(R.id.guidePermissionsAction, SettingsLink.PERMISSIONS)),
            Topic(R.id.guideTaskChat, R.drawable.ic_home_chat_outline, R.string.guide_chat_title,
                getString(R.string.guide_chat_body, getString(SettingsLink.MODELS.title), getString(R.string.tab_chat)),
                settings(R.id.guideModelsAction, SettingsLink.MODELS),
                tab(R.id.guideChatAction, R.id.chat)),
            Topic(R.id.guideTaskCapture, SettingsLink.CAPTURE.icon, R.string.guide_capture_title,
                getString(R.string.guide_capture_body, getString(SettingsLink.CAPTURE.title),
                    getString(SettingsLink.PERMISSIONS.title), getString(R.string.permission_listener_label)),
                settings(R.id.guideRulesAction, SettingsLink.CAPTURE),
                settings(R.id.guideListenerAction, SettingsLink.PERMISSIONS)),
            Topic(R.id.guideTaskTools, R.drawable.ic_home_tool_outline, R.string.guide_tools_title,
                getString(R.string.guide_tools_body, getString(R.string.tab_tools)),
                tab(R.id.guideToolsAction, R.id.tools)),
        )
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        expanded = savedInstanceState?.getInt(EXPANDED) ?: R.id.guideTaskItem
        ViewCompat.setAccessibilityPaneTitle(view, getString(R.string.guide_title))
        ViewCompat.setAccessibilityHeading(view.findViewById(R.id.guideHeading), true)
        view.findViewById<View>(R.id.guideClose).setOnClickListener { dismiss() }
        val nav = requireActivity().findViewById<BottomNavigationView>(R.id.bottomNav)
        childFragmentManager.setFragmentResultListener(QuickItemSheet.SAVED, viewLifecycleOwner) { key, data ->
            if (parentFragment is ScheduleFragment) parentFragmentManager.setFragmentResult(key, data)
            Toast.makeText(requireContext(), getString(R.string.guide_saved, getString(R.string.home_all)),
                Toast.LENGTH_SHORT).show()
            dismiss()
            nav.selectedItemId = R.id.schedule
        }

        val list = view.findViewById<LinearLayout>(R.id.guideTasks)
        val scroll = view.findViewById<ScrollView>(R.id.guideScroll)
        val rows = topics(nav).map { topic ->
            val row = layoutInflater.inflate(R.layout.row_guide_task, list, false)
            list.addView(row)
            val header = row.findViewById<View>(R.id.guideTaskHeader)
            header.id = topic.id
            row.findViewById<TextView>(R.id.guideTaskTitle).setText(topic.title)
            row.findViewById<TextView>(R.id.guideInstructions).text = topic.body
            row.findViewById<ImageView>(R.id.guideIcon).setImageResource(topic.icon)
            val buttons = row.findViewById<LinearLayout>(R.id.guideButtons)
            topic.actions.forEachIndexed { index, action ->
                val button = layoutInflater.inflate(R.layout.button_guide_action, buttons, false) as MaterialButton
                button.id = action.id
                button.text = action.label
                if (index > 0) {
                    button.backgroundTintList = ColorStateList.valueOf(requireContext().getColor(R.color.notify_control))
                    button.setTextColor(requireContext().getColor(R.color.notify_ink))
                }
                button.setOnClickListener { action.run() }
                buttons.addView(button)
            }
            row to header
        }
        fun render() {
            for ((row, header) in rows) {
                val open = expanded == header.id
                row.findViewById<View>(R.id.guideDetails).isVisible = open
                row.findViewById<View>(R.id.guideArrow).rotation = if (open) 180f else 0f
                row.findViewById<ImageView>(R.id.guideIcon).apply {
                    backgroundTintList = ColorStateList.valueOf(context.getColor(
                        if (open) R.color.notify_accent else R.color.notify_control))
                    setColorFilter(context.getColor(if (open) R.color.black else R.color.notify_muted))
                }
                ViewCompat.setStateDescription(header, getString(
                    if (open) R.string.guide_expanded else R.string.guide_collapsed))
            }
        }
        for ((row, header) in rows) {
            header.setOnClickListener {
                expanded = if (expanded == header.id) View.NO_ID else header.id
                render()
                if (expanded == header.id) list.doOnNextLayout {
                    if (row.top < scroll.scrollY || row.bottom > scroll.scrollY + scroll.height) {
                        scroll.smoothScrollTo(0, row.top)
                    }
                }
            }
        }
        render()
    }

    companion object {
        private const val TAG = "quick_start"
        private const val EXPANDED = "expanded_topic"

        fun show(manager: FragmentManager) {
            if (!manager.isStateSaved && manager.findFragmentByTag(TAG) == null) {
                QuickStartSheet().showNow(manager, TAG)
            }
        }
    }
}
