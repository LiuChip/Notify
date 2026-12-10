package com.example.qqaihelper.tools

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ThirdPartyToolPolicyTest {
    @Test
    fun importsAreDisabledUntilTheCurrentRiskWarningIsAccepted() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("third_party_tool_policy", Context.MODE_PRIVATE).edit().clear().commit()

        val policy = ThirdPartyToolPolicy(context)
        assertFalse(policy.isEnabled())
        assertTrue(policy.requiresEnableWarning())

        policy.enableAfterAcknowledgement()
        assertTrue(policy.isEnabled())
        assertFalse(policy.requiresEnableWarning())
        assertTrue(ThirdPartyToolPolicy(context).isEnabled())

        policy.disable()
        assertFalse(ThirdPartyToolPolicy(context).isEnabled())
    }
}
