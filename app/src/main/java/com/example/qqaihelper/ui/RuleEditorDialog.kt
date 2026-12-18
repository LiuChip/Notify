package com.example.qqaihelper.ui

import android.app.AlertDialog
import android.content.Context
import android.database.sqlite.SQLiteException
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.lifecycle.LifecycleCoroutineScope
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.KeywordMode
import java.text.NumberFormat
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Shared rule editor used by the legacy config screen and Settings rule manager. */
object RuleEditorDialog {
    fun show(context: Context, appName: String, packageName: String, onSaved: (() -> Unit)? = null) {
        show(context, null, appName, packageName, null, onSaved)
    }

    fun show(
        context: Context,
        scope: LifecycleCoroutineScope?,
        appName: String,
        packageName: String,
        statusView: TextView?,
        onSaved: (() -> Unit)? = null
    ) {
        val rules = HomeActivity.graphFor(context).captureRules
        val rule = rules.get(packageName) ?: return
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 20, 40, 20)
        }
        val scroll = ScrollView(context).apply { addView(container) }
        val stats = TextView(context).apply { visibility = android.view.View.GONE }
        container.addView(stats)
        val inputs = mutableListOf<EditText>()
        fun addKeyword(value: String = "") {
            container.addView(EditText(context).apply {
                hint = context.getString(R.string.dialog_filter_keyword_hint)
                setText(value)
            }.also(inputs::add))
        }
        (rule.keywords.ifEmpty { listOf("") }).forEach(::addKeyword)
        container.addView(Button(context).apply {
            setText(R.string.dialog_filter_add_keyword)
            setOnClickListener { addKeyword() }
        })
        val logic = Switch(context).apply {
            setText(if (rule.keywordMode == KeywordMode.AND) R.string.dialog_filter_logic_and else R.string.dialog_filter_logic_or)
            isChecked = rule.keywordMode == KeywordMode.AND
        }
        container.addView(logic)
        val genericSwitch = Switch(context).apply {
            setText(R.string.dialog_filter_generic_enabled)
            isChecked = rule.genericRuleEnabled
        }
        val prompt = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setHint(R.string.dialog_filter_generic_hint)
            setText(rule.genericPrompt.orEmpty())
            minLines = 3
            isEnabled = genericSwitch.isChecked
        }
        genericSwitch.setOnCheckedChangeListener { _, checked -> prompt.isEnabled = checked }
        container.addView(genericSwitch)
        container.addView(prompt)

        val builder = AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.dialog_filter_editor_title, appName))
            .setView(scroll)
            .setPositiveButton(R.string.dialog_save, null)
            .setNegativeButton(R.string.dialog_cancel, null)
        val dialog = builder.show()
        val loadStats: suspend () -> Unit = {
            val snapshot = withContext(Dispatchers.IO) {
                try { HomeActivity.graphFor(context).ruleStats.lastSevenDays(packageName, LocalDate.now()) }
                catch (_: SQLiteException) { null }
            }
            if (snapshot != null && dialog.isShowing) {
                val percent = NumberFormat.getPercentInstance()
                fun rate(count: Long, total: Long) = if (total == 0L) context.getString(R.string.dialog_filter_stats_no_rate)
                    else percent.format(count.toDouble() / total)
                val summary = context.getString(
                    R.string.dialog_filter_stats_summary, snapshot.captured, snapshot.keywordHit,
                    rate(snapshot.keywordHit, snapshot.captured), snapshot.genericJudged, snapshot.genericKept,
                    rate(snapshot.genericKept, snapshot.genericJudged)
                )
                stats.text = if (snapshot.genericJudged >= 10 && snapshot.genericKept.toDouble() / snapshot.genericJudged < 0.2)
                    "$summary\n${context.getString(R.string.dialog_filter_stats_low_rate)}" else summary
                stats.visibility = android.view.View.VISIBLE
            }
        }
        if (scope != null) scope.launch { loadStats() }
        else MainScope().launch { loadStats() }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val keywords = inputs.map { it.text.toString().trim() }.filter(String::isNotEmpty)
            val genericPrompt = prompt.text.toString().trim().ifEmpty { null }
            if (genericSwitch.isChecked && genericPrompt == null) {
                prompt.error = context.getString(R.string.dialog_filter_generic_required)
                prompt.requestFocus()
                return@setOnClickListener
            }
            val saved = rules.updateFilters(packageName, keywords,
                if (logic.isChecked) KeywordMode.AND else KeywordMode.OR,
                genericSwitch.isChecked, genericPrompt)
            statusView?.setText(if (saved) R.string.dialog_filter_saved else R.string.dialog_filter_save_fail)
            if (saved) onSaved?.invoke()
            dialog.dismiss()
        }
    }
}
