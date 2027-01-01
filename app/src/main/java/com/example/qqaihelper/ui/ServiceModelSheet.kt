package com.example.qqaihelper.ui

import android.content.Intent
import android.os.Bundle
import android.text.style.RelativeSizeSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.text.inSpans
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.qqaihelper.ModelServicesActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.ai.ModelServices
import com.example.qqaihelper.ai.ServiceModel
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

/** One flat list of concrete models. The service name disambiguates identical model IDs. */
class ServiceModelSheet : BottomSheetDialogFragment(R.layout.sheet_service_models) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val args = requireArguments()
        val chat = args.getBoolean("chat")
        val services = ModelServices(requireContext())
        val models = services.models()
        val pinned = args.getBoolean("pinned")
        val selection = if (pinned) selection(args) else null
        val title = view.findViewById<TextView>(R.id.serviceModelTitle)
        if (chat) title.setText(R.string.chat_service_chat)
        ViewCompat.setAccessibilityHeading(title, true)
        ViewCompat.setAccessibilityPaneTitle(view, title.text)

        fun finish(model: ServiceModel?) {
            val result = result(target(args), model)
            dismiss()
            parentFragmentManager.setFragmentResult(requireNotNull(args.getString("request")), result)
        }

        fun manage() {
            startActivity(Intent(requireContext(), ModelServicesActivity::class.java))
            dismiss()
        }

        view.findViewById<View>(R.id.serviceModelManage).apply {
            isVisible = chat && models.isNotEmpty()
            setOnClickListener { manage() }
        }
        val list = view.findViewById<RecyclerView>(R.id.serviceModelList)
        val adapter = Options(selection, ::finish)
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter
        list.itemAnimator = null
        val follow = view.findViewById<RadioButton>(R.id.serviceModelFollow).apply {
            isChecked = !pinned
            val primary = services.primary()
            val defaultName = when {
                services.localEnabled -> getString(R.string.chat_service_local)
                primary != null -> getString(R.string.chat_service_model_label, primary.name, primary.model)
                else -> null
            }
            text = label(getString(R.string.chat_service_follow), defaultName)
            setOnClickListener { finish(null) }
        }
        val empty = view.findViewById<TextView>(R.id.serviceModelEmpty)
        val search = view.findViewById<EditText>(R.id.serviceModelSearch)
        search.isVisible = models.isNotEmpty()
        if (chat && models.isEmpty()) {
            view.findViewById<View>(R.id.serviceModelAdd).apply {
                isVisible = true
                setOnClickListener { manage() }
            }
        }
        fun render(query: String) {
            val rows = models.filter { it.name.contains(query, true) || it.model.contains(query, true) }
            follow.isVisible = query.isEmpty() && (!chat || rows.isNotEmpty() || pinned || services.localEnabled)
            empty.isVisible = rows.isEmpty() && (!chat || models.isNotEmpty())
            empty.setText(if (models.isEmpty()) R.string.chat_service_empty else R.string.chat_service_none)
            adapter.submitList(rows) { list.scrollToPosition(0) }
        }
        search.doAfterTextChanged { render(it.toString().trim()) }
        render("")
    }

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.state = BottomSheetBehavior.STATE_EXPANDED
    }

    private class Option(val button: RadioButton) : RecyclerView.ViewHolder(button)

    private class Options(
        private val selected: ServiceModel?,
        private val onPick: (ServiceModel) -> Unit,
    ) : ListAdapter<ServiceModel, Option>(object : DiffUtil.ItemCallback<ServiceModel>() {
        override fun areItemsTheSame(old: ServiceModel, new: ServiceModel) =
            old.serviceId == new.serviceId && old.model == new.model
        override fun areContentsTheSame(old: ServiceModel, new: ServiceModel) = old == new
    }) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Option = Option(
            LayoutInflater.from(parent.context).inflate(R.layout.row_service_model, parent, false) as RadioButton,
        )

        override fun onBindViewHolder(holder: Option, position: Int) {
            val model = getItem(position)
            holder.button.apply {
                text = label(model.model, model.name)
                isChecked = selected != null && model.serviceId == selected.serviceId && model.model == selected.model &&
                    model.identity == selected.identity
                setOnClickListener { onPick(model) }
            }
        }
    }

    internal companion object {
        const val CHAT = "chat_model"

        fun create(request: String, target: String, selection: ServiceModel?, pinned: Boolean, chat: Boolean = false) =
            ServiceModelSheet().apply {
                arguments = result(target, selection).apply {
                    putString("request", request)
                    putBoolean("pinned", pinned)
                    putBoolean("chat", chat)
                }
            }

        private fun result(target: String, model: ServiceModel?) = bundleOf(
            "target" to target, "service" to model?.serviceId, "model" to model?.model,
            "name" to model?.name, "identity" to model?.identity,
        )

        fun target(data: Bundle): String = requireNotNull(data.getString("target"))

        fun selection(data: Bundle): ServiceModel? = data.getString("service")?.let {
            ServiceModel(it, requireNotNull(data.getString("model")),
                requireNotNull(data.getString("name")), requireNotNull(data.getString("identity")))
        }
    }
}

private fun TextView.label(title: String, subtitle: String?) = buildSpannedString {
    append(title)
    if (subtitle != null) {
        append('\n')
        color(context.getColor(R.color.notify_muted)) {
            inSpans(RelativeSizeSpan(0.83f)) { append(subtitle) }
        }
    }
}
