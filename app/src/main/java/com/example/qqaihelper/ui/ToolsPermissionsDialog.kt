package com.example.qqaihelper.ui

import android.app.Dialog
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import androidx.fragment.app.DialogFragment
import com.example.qqaihelper.R
import com.example.qqaihelper.agent.ChatCapability
import com.example.qqaihelper.agent.ChatToolPolicy
import com.google.android.material.switchmaterial.SwitchMaterial

/** Keep changes local until Save. The separate quick switch controls CREATE. */
class ToolsPermissionsDialog : DialogFragment() {
    companion object {
        const val SAVED = "tools.permissions.saved"
    }

    private val toggles = linkedMapOf<ChatCapability, SwitchMaterial>()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val policy = ChatToolPolicy(requireContext())
        val page = ToolsPage(requireContext(), getString(R.string.chat_permissions))
        val names = resources.getStringArray(R.array.chat_permission_groups)
        val groups = ChatCapability.entries.filterNot { it == ChatCapability.CREATE }
        page.label(page.body, getString(R.string.chat_permissions_hint), note = true)
        val calendar = setOf(ChatCapability.QUERY, ChatCapability.EDIT, ChatCapability.REMINDERS, ChatCapability.AVAILABILITY)
        groups.groupBy { it in calendar }.forEach { (isCalendar, entries) ->
            page.heading(if (isCalendar) R.string.tools_group_calendar else R.string.tools_group_workspace)
            val card = page.card()
            entries.forEach { capability ->
                val row = LinearLayout(page.context).apply { gravity = Gravity.CENTER_VERTICAL }
                val name = names[groups.indexOf(capability)]
                val label = page.label(row, name)
                label.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                val toggle = SwitchMaterial(page.context).apply {
                    tag = "permission-${capability.name}"
                    contentDescription = name
                    minimumHeight = resources.getDimensionPixelSize(R.dimen.notify_settings_action_height)
                    thumbTintList = context.getColorStateList(R.color.notify_switch_thumb)
                    trackTintList = context.getColorStateList(R.color.notify_switch_track)
                    isChecked = savedInstanceState?.getBoolean(capability.name, policy.enabled(capability))
                        ?: policy.enabled(capability)
                }
                toggles[capability] = toggle
                row.addView(toggle)
                card.addView(row)
            }
        }
        page.action(R.string.tools_save_changes, primary = true) {
            toggles.forEach { (capability, toggle) ->
                if (policy.enabled(capability) != toggle.isChecked) policy.setEnabled(capability, toggle.isChecked)
            }
            parentFragmentManager.setFragmentResult(SAVED, Bundle())
            dismiss()
        }
        return page
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        toggles.forEach { (capability, toggle) -> outState.putBoolean(capability.name, toggle.isChecked) }
    }

    override fun onDestroyView() {
        toggles.clear()
        super.onDestroyView()
    }
}
