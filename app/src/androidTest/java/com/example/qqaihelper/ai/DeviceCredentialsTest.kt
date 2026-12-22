package com.example.qqaihelper.ai

import android.content.Context
import android.security.NetworkSecurityPolicy
import androidx.core.content.FileProvider
import java.io.File
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.qqaihelper.ai.ModelCredentials.Slot
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceCredentialsTest {
    @Test fun privateLogsAndModelFilesHaveNoShareableUri() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        for (name in listOf("app_log.txt", "model_manifest.json")) {
            assertThrows(IllegalArgumentException::class.java) {
                FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", File(app.filesDir, name))
            }
        }
    }

    @Test fun actualDeviceKeySurvivesReopeningAndBothSlotsMigrate() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val prefs = app.getSharedPreferences("model_credentials_instrumentation", Context.MODE_PRIVATE)
        try {
            for (slot in Slot.entries) {
                val endpoint = "https://fixture.example/v1"
                val secret = java.util.UUID.randomUUID().toString()
                prefs.edit().clear().putString(slot.endpoint, endpoint).putString("api_key", secret).commit()
                assertTrue(ModelCredentials().migrate(prefs, slot))
                assertFalse(prefs.contains("api_key"))
                assertFalse(prefs.all.values.contains(secret))
                assertTrue(secret == ModelCredentials().read(prefs.all, slot))
                assertTrue(ModelCredentials().migrate(prefs, slot))
            }
        } finally {
            prefs.edit().clear().commit()
        }
    }

    @Test fun androidRejectsRemoteCleartextAndAllowsBundledModel() {
        val policy = NetworkSecurityPolicy.getInstance()
        assertFalse(policy.isCleartextTrafficPermitted("example.test"))
        assertFalse(policy.isCleartextTrafficPermitted("192.168.1.2"))
        assertTrue(policy.isCleartextTrafficPermitted("127.0.0.1"))
    }
}
