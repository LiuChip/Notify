package com.example.qqaihelper.ui

import android.os.Bundle
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.tools.ThirdPartyToolPolicy
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Settings surface for the explicit, app-wide third-party tool import opt-in. */
class SecuritySettingsActivity : BaseActivity() {
    private lateinit var policy: ThirdPartyToolPolicy
    private lateinit var enabledSwitch: android.widget.Switch
    private var changingSwitchProgrammatically = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_security_settings)
        title = getString(R.string.security_settings_title)
        policy = ThirdPartyToolPolicy(applicationContext)
        enabledSwitch = findViewById(R.id.thirdPartyToolsEnabled)
        setSwitchChecked(policy.isEnabled())
        enabledSwitch.setOnCheckedChangeListener { _, checked ->
            if (changingSwitchProgrammatically) return@setOnCheckedChangeListener
            if (!checked) {
                policy.disable()
                return@setOnCheckedChangeListener
            }
            if (policy.requiresEnableWarning()) {
                setSwitchChecked(false)
                showEnableWarning()
            } else {
                // Acknowledgement is already stored for this warning version.
                policy.enableAfterAcknowledgement()
            }
        }
    }

    private fun showEnableWarning() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.third_party_tools_warning_title)
            .setMessage(R.string.third_party_tools_warning_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.third_party_tools_warning_confirm) { _, _ ->
                policy.enableAfterAcknowledgement()
                setSwitchChecked(true)
            }
            .show()
    }

    private fun setSwitchChecked(checked: Boolean) {
        changingSwitchProgrammatically = true
        enabledSwitch.isChecked = checked
        changingSwitchProgrammatically = false
    }
}
