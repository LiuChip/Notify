package com.example.qqaihelper.ui

import android.app.DatePickerDialog
import android.database.sqlite.SQLiteException
import android.os.Bundle
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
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
    private lateinit var rows: LinearLayout
    private lateinit var add: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.profile_title)
        val root = column()
        root.addView(TextView(this).apply {
            setText(R.string.profile_title)
            textSize = 24f
            androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
        })
        add = button(R.string.profile_add) { edit(null) }
        root.addView(add)
        rows = column()
        root.addView(ScrollView(this).apply { addView(rows) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        update()
    }

    private fun update(change: (() -> Boolean)? = null) {
        add.isEnabled = false
        rows.removeAllViews()
        lifecycleScope.launch {
            try {
                val (saved, entries) = withContext(Dispatchers.IO) {
                    (change?.invoke() ?: true) to graph.profiles.listForManagement(graph.clock.now())
                }
                if (!saved) showError()
                if (entries.isEmpty()) rows.addView(TextView(this@ProfileActivity).apply {
                    setText(R.string.profile_empty)
                })
                entries.forEach(::append)
            } catch (_: SQLiteException) {
                showError()
            } finally {
                add.isEnabled = true
            }
        }
    }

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
        )
        rows.addView(TextView(this).apply { text = entry.fact; textSize = 18f })
        rows.addView(TextView(this).apply { text = details })
        if (entry.status == "pending") rows.addView(button(R.string.profile_confirm) {
            update { graph.profiles.confirm(entry.id, graph.clock.now()) }
        })
        val editLabel = if (entry.isExpired) R.string.profile_expired_review else R.string.profile_edit
        rows.addView(button(editLabel) { edit(entry) }.apply {
            if (entry.isExpired) tag = "review-expired-profile-${entry.id}"
        })
        rows.addView(button(R.string.profile_delete) {
            MaterialAlertDialogBuilder(this).setTitle(R.string.profile_delete)
                .setMessage(entry.fact).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.profile_delete) { _, _ -> update { graph.profiles.delete(entry.id) } }
                .show()
        })
    }

    private fun edit(entry: ProfileEntry?) {
        val form = column()
        val fact = EditText(this).apply {
            setHint(R.string.profile_fact)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setText(entry?.fact.orEmpty())
        }
        form.addView(fact)
        val zone = ZoneId.systemDefault()
        var expiry = entry?.expiresAt
        val expiryPicker = MaterialButton(this).apply { text = formatExpiry(expiry) }
        expiryPicker.setOnClickListener {
            val date = expiry?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: LocalDate.now(zone)
            DatePickerDialog(this, { _, year, month, day ->
                expiry = LocalDate.of(year, month + 1, day).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
                expiryPicker.text = formatExpiry(expiry)
            }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }
        form.addView(expiryPicker)
        form.addView(button(R.string.profile_clear_expiry) {
            expiry = null
            expiryPicker.text = formatExpiry(null)
        })
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (entry == null) R.string.profile_add else R.string.profile_edit)
            .setView(ScrollView(this).apply { addView(form) })
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(R.string.dialog_save, null).show()
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val text = fact.text.toString().trim()
            if (text.isEmpty()) {
                fact.error = getString(R.string.profile_fact)
                fact.requestFocus()
                return@setOnClickListener
            }
            dialog.dismiss()
            val savedExpiry = expiry
            val source = getString(R.string.profile_user_source)
            update { graph.profiles.upsertUserFact(entry?.id, text, 1.0, source, savedExpiry, graph.clock.now()) != null }
        }
    }

    private fun formatExpiry(value: Long?): String = if (value == null) getString(R.string.profile_no_expiry) else {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(value))
    }

    private fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val inset = (16 * resources.displayMetrics.density).toInt()
        setPadding(inset, inset, inset, inset)
    }

    private fun button(label: Int, action: () -> Unit) = MaterialButton(this).apply {
        setText(label)
        setOnClickListener { action() }
    }

    private fun showError() = Toast.makeText(this, R.string.profile_error, Toast.LENGTH_SHORT).show()
}
