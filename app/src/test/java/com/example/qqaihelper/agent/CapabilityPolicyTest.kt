package com.example.qqaihelper.agent

import com.example.qqaihelper.security.AppAccess
import com.example.qqaihelper.security.CapabilityPolicy
import com.example.qqaihelper.security.SystemAccess
import org.junit.Assert.*
import org.junit.Test

class CapabilityPolicyTest {
    @Test fun independentLiveSystemAppAndAgentGates() {
        val system = mutableSetOf(SystemAccess.LISTENER)
        val app = mutableSetOf(AppAccess.NOTIFICATION_CAPTURE)
        val agent = mutableSetOf<ChatCapability>()
        val policy = CapabilityPolicy(system::contains, app::contains, agent::contains)
        assertTrue(policy.captureAllowed())
        system.clear()
        assertFalse(policy.captureAllowed())
        app.clear()
        system += SystemAccess.LISTENER
        assertFalse(policy.captureAllowed())
        assertFalse(policy.chatAllowed("query_schedule"))
        agent += ChatCapability.PACKAGES
        assertFalse(policy.chatAllowed("run_tool"))
        agent += ChatCapability.FILES
        assertTrue(policy.chatAllowed("run_tool"))
        assertFalse(policy.chatAllowed("import_tool"))
        app += AppAccess.THIRD_PARTY_TOOLS
        assertTrue(policy.chatAllowed("import_tool"))
        agent -= ChatCapability.FILES
        assertFalse(policy.chatAllowed("import_tool"))
        assertFalse(policy.chatAllowed("run_tool"))
        assertFalse(policy.chatAllowed("unknown"))
    }
}
