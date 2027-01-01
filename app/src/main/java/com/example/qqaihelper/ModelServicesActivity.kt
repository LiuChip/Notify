package com.example.qqaihelper

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.example.qqaihelper.ai.ModelBindingStore
import com.example.qqaihelper.ai.ModelServices
import com.example.qqaihelper.ai.ServiceInfo
import com.example.qqaihelper.ui.ServiceModelSheet
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar

/** Service settings and task bindings use the saved directory, even when a service is offline. */
class ModelServicesActivity : BaseActivity() {
    private val services by lazy { ModelServices(this) }
    private lateinit var rows: LinearLayout
    private val taskBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = showTasks(false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_model_services)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.modelServicesRoot)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        rows = findViewById(R.id.modelServicesRows)
        taskBack.isEnabled = savedInstanceState?.getBoolean(SHOW_TASKS) ?: intent.getBooleanExtra(SHOW_TASKS, false)
        onBackPressedDispatcher.addCallback(this, taskBack)
        findViewById<View>(R.id.modelServicesBack).setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        findViewById<View>(R.id.modelServicesAdd).setOnClickListener {
            edit(if (services.list().isEmpty()) services.defaultId else services.newId())
        }
        findViewById<View>(R.id.modelServicesTasks).setOnClickListener { showTasks(true) }
        supportFragmentManager.setFragmentResultListener(PICK_TASK_MODEL, this) { _, result ->
            val purpose = ServiceModelSheet.target(result)
            if (purpose in ModelBindingStore.purposes) {
                refreshAfter(services.bind(purpose, ServiceModelSheet.selection(result)))
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(SHOW_TASKS, taskBack.isEnabled)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun showTasks(show: Boolean) {
        taskBack.isEnabled = show
        findViewById<ScrollView>(R.id.modelServicesScroll).scrollTo(0, 0)
        render()
    }

    private fun render() {
        val tasks = taskBack.isEnabled
        val title = findViewById<TextView>(R.id.modelServicesTitle)
        title.setText(if (tasks) R.string.model_services_tasks else R.string.model_services_title)
        ViewCompat.setAccessibilityHeading(title, true)
        ViewCompat.setAccessibilityPaneTitle(findViewById(R.id.modelServicesRoot), title.text)
        findViewById<View>(R.id.modelServicesAdd).isVisible = !tasks
        val list = if (tasks) emptyList() else services.list()
        findViewById<View>(R.id.modelServicesTasks).isVisible = !tasks &&
            (list.isNotEmpty() || services.localEnabled || ModelBindingStore.purposes.any { services.taskLabel(it) != null })
        rows.removeAllViews()
        val hint = if (tasks) {
            ModelBindingStore.purposes.forEach(::addTask)
            R.string.model_services_task_hint
        } else {
            val defaultId = services.defaultId
            list.sortedByDescending { it.id == defaultId }.forEach(::addService)
            when {
                services.localEnabled -> R.string.model_services_local
                list.isEmpty() -> R.string.model_services_empty
                else -> null
            }
        }
        findViewById<TextView>(R.id.modelServicesHint).apply {
            isVisible = hint != null
            if (hint != null) setText(hint)
        }
    }

    private fun row(title: String, subtitle: String, open: () -> Unit): View {
        val row = layoutInflater.inflate(R.layout.row_model_service, rows, false)
        row.clipToOutline = true
        row.findViewById<TextView>(R.id.modelServiceName).text = title
        row.findViewById<TextView>(R.id.modelServiceModel).text = subtitle
        row.findViewById<View>(R.id.modelServiceBody).setOnClickListener { open() }
        rows.addView(row)
        return row
    }

    private fun addService(info: ServiceInfo) {
        val saved = info.id == services.defaultId
        val active = saved && !services.localEnabled
        val row = row(info.name, info.model.ifBlank { getString(R.string.model_services_unset) }) { edit(info.id) }
        val count = resources.getQuantityString(R.plurals.model_services_count, info.count, info.count)
        row.findViewById<TextView>(R.id.modelServiceDetails).apply {
            isVisible = true
            text = when {
                active -> getString(R.string.model_services_default, count)
                saved -> getString(R.string.model_services_saved, count)
                else -> count
            }
            if (active) setTextColor(getColor(R.color.notify_action))
        }
        row.findViewById<View>(R.id.modelServiceMore).apply {
            isVisible = !active
            contentDescription = getString(R.string.model_services_options, info.name)
            setOnClickListener { manage(info) }
        }
    }

    private fun addTask(purpose: String) {
        val title = when (purpose) {
            "notification_filter" -> R.string.model_services_notification_filter
            "notification" -> R.string.model_services_notification
            "analysis" -> R.string.model_services_analysis
            "document" -> R.string.model_services_document
            "organizer" -> R.string.model_services_organizer
            "subtask_decomposition" -> R.string.model_services_subtask_decomposition
            "tool_learning" -> R.string.model_services_tool_learning
            "tool_relearn" -> R.string.model_services_tool_relearn
            else -> error("No label for task $purpose")
        }
        val label = services.taskLabel(purpose)
        row(getString(title), label ?: getString(R.string.model_services_follow)) {
            ServiceModelSheet.create(PICK_TASK_MODEL, purpose, services.taskModel(purpose), label != null)
                .show(supportFragmentManager, PICK_TASK_MODEL)
        }
    }

    private fun edit(id: String) {
        startActivity(Intent(this, ModelEndpointActivity::class.java).putExtra(ModelServices.EXTRA_ID, id))
    }

    private fun manage(info: ServiceInfo) {
        val options = buildList {
            add(R.string.model_services_edit)
            add(R.string.model_services_choose)
            if (info.id != services.defaultId) add(R.string.model_services_remove)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(info.name)
            .setItems(options.map { getString(it) }.toTypedArray()) { _, index ->
                when (options[index]) {
                    R.string.model_services_edit -> edit(info.id)
                    R.string.model_services_choose -> confirm(info, remove = false)
                    R.string.model_services_remove -> confirm(info, remove = true)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirm(info: ServiceInfo, remove: Boolean) {
        val title = if (remove) R.string.model_services_remove_title else R.string.model_services_switch_title
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(title, info.name))
            .setMessage(if (remove) R.string.model_services_remove_body else R.string.model_services_switch_body)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(if (remove) R.string.model_services_remove else R.string.model_services_choose) { _, _ ->
                refreshAfter(if (remove) services.remove(info.id) else services.setDefault(info.id))
            }
            .show()
    }

    private fun refreshAfter(saved: Boolean) {
        render()
        if (!saved) Snackbar.make(rows, R.string.model_services_error, Snackbar.LENGTH_LONG).show()
    }

    private companion object {
        const val SHOW_TASKS = "show_tasks"
        const val PICK_TASK_MODEL = "pick_task_model"
    }
}
