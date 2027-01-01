package com.example.qqaihelper.ui

import android.app.DatePickerDialog
import android.database.sqlite.SQLiteException
import android.os.Bundle
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ProfileEntry
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ProfileActivity : BaseActivity() {
    private val graph by lazy { HomeActivity.graphFor(this) }
    private lateinit var page: DataPage
    private lateinit var rows: LinearLayout
    private lateinit var add: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = DataPage(this, R.string.profile_title)
        rows = page.body
        add = page.button(R.string.profile_add, primary = true) { edit(null) }.apply {
            id = R.id.profileAdd
        }
        page.footer(add)
        update()
    }

    private fun update(dialog: AlertDialog? = null, change: (() -> Boolean)? = null) {
        if (!add.isEnabled) return
        add.isEnabled = false
        dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = false
        lifecycleScope.launch {
            try {
                if (change != null) {
                    if (!withContext(Dispatchers.IO) { change() }) {
                        showError()
                        return@launch
                    }
                    dialog?.dismiss()
                }
                val entries = withContext(Dispatchers.IO) { graph.profiles.listForManagement(graph.clock.now()) }
                rows.removeAllViews()
                if (entries.isEmpty()) rows.addView(page.empty(R.string.profile_empty))
                entries.groupBy { displayCategory(it.category) }.forEach { (category, facts) ->
                    rows.addView(page.label(category, heading = true).apply {
                        setPadding(page.dp(4), page.dp(4), page.dp(4), page.dp(8))
                    })
                    facts.forEach(::append)
                }
            } catch (_: SQLiteException) {
                if (dialog?.isShowing == true) showError() else {
                    rows.removeAllViews()
                    rows.addView(page.empty(R.string.profile_error).apply {
                        addView(page.button(R.string.today_retry) { update() })
                    })
                }
            } finally {
                dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = true
                add.isEnabled = true
            }
        }
    }

    private fun displayCategory(category: String) =
        if (category == "general") getString(R.string.profile_general_category) else category

    private fun append(entry: ProfileEntry) {
        val status = when {
            entry.status == "pending" -> R.string.profile_pending
            entry.isExpired -> R.string.profile_expired
            entry.status != "active" -> R.string.profile_inactive
            else -> R.string.profile_active
        }
        val details = getString(
            R.string.profile_details, getString(status),
            NumberFormat.getPercentInstance().format(entry.confidence),
            entry.source ?: getString(R.string.profile_unknown), formatExpiry(entry.expiresAt)
        ) + "\n" + getString(R.string.profile_updated_at, formatTimestamp(entry.updatedAt))
        val card = page.card()
        val key = entry.profileKey?.takeIf(String::isNotBlank)
        if (key != null) card.addView(page.label(key))
        card.addView(page.label(entry.fact, heading = true))
        entry.description?.takeIf(String::isNotBlank)?.let { card.addView(page.label(it)) }
        card.addView(page.label(details))
        if (entry.status == "pending") card.addView(page.button(R.string.profile_confirm, primary = true) {
            update { graph.profiles.confirm(entry.id, graph.clock.now()) }
        })
        val editLabel = if (entry.isExpired) R.string.profile_expired_review else R.string.profile_edit
        card.addView(page.actions(
            page.button(R.string.profile_delete, danger = true) {
                MaterialAlertDialogBuilder(this).setTitle(R.string.profile_delete)
                    .setMessage(getString(R.string.data_delete_profile, entry.fact))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.profile_delete) { _, _ -> update { graph.profiles.delete(entry.id) } }
                    .show()
            },
            page.button(editLabel) { if (add.isEnabled) edit(entry) }.apply {
                if (entry.isExpired) tag = "review-expired-profile-${entry.id}"
            }
        ))
        rows.addView(card)
    }

    private fun edit(entry: ProfileEntry?) {
        val form = page.column().apply { setPadding(page.dp(24), 0, page.dp(24), page.dp(8)) }
        val originalCategory = entry?.category ?: "general"
        val category = field(form, R.string.profile_category, displayCategory(originalCategory))
        val key = field(form, R.string.profile_key, entry?.profileKey.orEmpty())
        val fact = field(form, R.string.profile_fact, entry?.fact.orEmpty(), multiline = true)
        val description = field(form, R.string.profile_description, entry?.description.orEmpty(), multiline = true)
        val zone = ZoneId.systemDefault()
        var expiry = entry?.expiresAt
        fun expiryLabel() = if (expiry == null) getString(R.string.profile_set_expiry)
            else getString(R.string.profile_expiry_date, formatExpiry(expiry))
        val expiryPicker = page.button(R.string.profile_set_expiry)
        expiryPicker.text = expiryLabel()
        val clearExpiry = page.button(R.string.profile_clear_expiry)
        clearExpiry.setOnClickListener {
            expiry = null
            expiryPicker.text = expiryLabel()
            clearExpiry.visibility = android.view.View.GONE
        }
        clearExpiry.visibility = if (expiry == null) android.view.View.GONE else android.view.View.VISIBLE
        expiryPicker.setOnClickListener {
            val date = expiry?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: LocalDate.now(zone)
            DatePickerDialog(this, { _, year, month, day ->
                expiry = LocalDate.of(year, month + 1, day).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
                expiryPicker.text = expiryLabel()
                clearExpiry.visibility = android.view.View.VISIBLE
            }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }
        form.addView(expiryPicker)
        form.addView(clearExpiry)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (entry == null) R.string.profile_add else R.string.profile_edit)
            .setView(ScrollView(this).apply { addView(form) })
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(R.string.dialog_save, null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val text = fact.text.toString().trim()
            if (text.isEmpty()) {
                fact.error = getString(R.string.profile_fact)
                fact.requestFocus()
                return@setOnClickListener
            }
            val savedExpiry = expiry
            val source = getString(R.string.profile_user_source)
            val group = category.text.toString().trim().let {
                when {
                    it == displayCategory(originalCategory) -> originalCategory
                    it.isEmpty() || it == displayCategory("general") -> "general"
                    else -> it
                }
            }
            val name = key.text.toString().trim().takeIf(String::isNotEmpty)
            val note = description.text.toString().trim().takeIf(String::isNotEmpty)
            update(dialog) {
                graph.profiles.upsertUserFact(
                    entry?.id, text, 1.0, source, savedExpiry, graph.clock.now(),
                    group, name, note
                ) != null
            }
        }
    }

    private fun field(form: LinearLayout, label: Int, value: String, multiline: Boolean = false): EditText {
        val field = EditText(this).apply {
            id = android.view.View.generateViewId()
            textSize = 16f
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                (if (multiline) android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
            if (multiline) minLines = 2
            setText(value)
        }
        form.addView(page.label(getString(label)).apply { labelFor = field.id })
        form.addView(field)
        return field
    }

    private fun formatExpiry(value: Long?): String = if (value == null) getString(R.string.profile_no_expiry) else {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(value))
    }

    private fun formatTimestamp(value: Long): String = DateTimeFormatter
        .ofLocalizedDateTime(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(value))

    private fun showError() = Toast.makeText(this, R.string.profile_error, Toast.LENGTH_SHORT).show()
}
