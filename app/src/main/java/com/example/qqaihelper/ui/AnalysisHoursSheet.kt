package com.example.qqaihelper.ui

import android.app.TimePickerDialog
import android.content.Context
import android.os.Bundle
import android.view.View
import android.widget.CompoundButton
import android.widget.TextView
import androidx.core.view.isVisible
import com.example.qqaihelper.R
import com.example.qqaihelper.ScheduleWindow
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import java.util.Locale

/** Edit a private draft until Save. The listener reads the same three preferences. */
class AnalysisHoursSheet : BottomSheetDialogFragment(R.layout.sheet_analysis_hours) {
    private var start = 0
    private var end = 0
    private var limited = false
    private var picker: TimePickerDialog? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val prefs = requireContext().getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        start = savedInstanceState?.getInt(START) ?: minutes(prefs.getString(START, null), ScheduleWindow.DEFAULT_START)
        end = savedInstanceState?.getInt(END) ?: minutes(prefs.getString(END, null), ScheduleWindow.DEFAULT_END)
        limited = savedInstanceState?.getBoolean(ENABLED) ?: prefs.getBoolean(ENABLED, false)
        val enabled = view.findViewById<CompoundButton>(R.id.analysisLimited)
        val save = view.findViewById<View>(R.id.analysisSave)

        fun render() {
            view.findViewById<View>(R.id.analysisTimes).isVisible = limited
            view.findViewById<TextView>(R.id.analysisStartTime).text = clock(start)
            view.findViewById<TextView>(R.id.analysisEndTime).text = until(requireContext(), start, end)
            view.findViewById<View>(R.id.analysisInvalid).isVisible = limited && start == end
            save.isEnabled = !limited || start != end
        }

        fun pick(current: Int, update: (Int) -> Unit) {
            picker = TimePickerDialog(requireContext(), { _, hour, minute ->
                update(hour * 60 + minute)
                render()
            }, current / 60, current % 60, true).also { it.show() }
        }

        enabled.isChecked = limited
        enabled.setOnCheckedChangeListener { _, checked -> limited = checked; render() }
        view.findViewById<View>(R.id.analysisStart).setOnClickListener { pick(start) { start = it } }
        view.findViewById<View>(R.id.analysisEnd).setOnClickListener { pick(end) { end = it } }
        save.setOnClickListener {
            prefs.edit().putBoolean(ENABLED, limited)
                .putString(START, clock(start)).putString(END, clock(end)).apply()
            parentFragmentManager.setFragmentResult(RESULT, Bundle())
            dismiss()
        }
        render()
    }

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.state = BottomSheetBehavior.STATE_EXPANDED
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(ENABLED, limited)
        outState.putInt(START, start)
        outState.putInt(END, end)
    }

    override fun onDestroyView() {
        picker?.dismiss()
        picker = null
        super.onDestroyView()
    }

    companion object {
        const val RESULT = "analysisHoursSaved"
        private const val ENABLED = "schedule_enabled"
        private const val START = "schedule_start"
        private const val END = "schedule_end"

        private fun minutes(value: String?, fallback: String) =
            ScheduleWindow.timeToMinutes(value.orEmpty()) ?: checkNotNull(ScheduleWindow.timeToMinutes(fallback))

        private fun clock(minutes: Int) = String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60)
        private fun until(context: Context, start: Int, end: Int) =
            if (end < start) context.getString(R.string.hub_tomorrow, clock(end)) else clock(end)

        fun summary(context: Context): String {
            val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
            if (!prefs.getBoolean(ENABLED, false)) return context.getString(R.string.hub_all_day)
            val start = ScheduleWindow.timeToMinutes(prefs.getString(START, ScheduleWindow.DEFAULT_START).orEmpty())
            val end = ScheduleWindow.timeToMinutes(prefs.getString(END, ScheduleWindow.DEFAULT_END).orEmpty())
            if (start == null || end == null || start == end) return context.getString(R.string.hub_invalid)
            return clock(start) + " – " + until(context, start, end)
        }
    }
}
