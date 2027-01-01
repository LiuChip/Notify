package com.example.qqaihelper.ai

import com.example.qqaihelper.ai.ModelCredentials.Slot.IMAGE
import com.example.qqaihelper.ai.ModelCredentials.Slot.TEXT
import javax.crypto.KeyGenerator
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Robolectric has no device Keystore. Use an ephemeral key with the production storage code. */
internal fun testCredentials(): ModelCredentials {
    val key = KeyGenerator.getInstance("AES").generateKey()
    return ModelCredentials { key }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelCredentialsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences(TEXT.file, 0)
    private val credentials = testCredentials()
    private val endpoint = "https://one.example/v1"

    @Test fun keylessRequiresExplicitConsentAndIsNotPortableToAnotherPort() {
        val local = "http://localhost:8123/v1"
        val settings = CloudModelSettings(prefs, credentials)
        assertTrue(settings.save(local, "", "demo", clear = false))
        assertNull(credentials.requestKey(prefs.all, TEXT))
        assertTrue(settings.save(local, "", "demo", clear = false, keyless = true))
        assertEquals("", credentials.requestKey(prefs.all, TEXT))
        assertFalse(settings.save(endpoint, "", "demo", clear = false, keyless = true))
        assertFalse(settings.save(local, "fixture", "demo", clear = false, keyless = true))
        prefs.edit().putString(TEXT.endpoint, "http://localhost:8124/v1").commit()
        assertNull(credentials.requestKey(prefs.all, TEXT))
        assertTrue(settings.save(local, "fixture", "demo", clear = false))
        assertFalse(settings.keyless)
        assertNull(settings.resolve("http://localhost:8124/v1", ""))
        assertEquals("fixture", settings.resolve(local, ""))
    }

    @After fun cleanup() { prefs.edit().clear().commit() }

    @Test fun migrateOnceAndRejectMismatchedOrUnavailableKey() {
        prefs.edit().putString(TEXT.endpoint, endpoint).putString("api_key", "fixture")
            .putString("model_name", "unchanged").commit()
        assertTrue(credentials.migrate(prefs, TEXT))
        val values = prefs.all
        assertFalse(values.containsKey("api_key"))
        assertFalse(values.values.contains("fixture"))
        assertEquals("fixture", credentials.read(values, TEXT))
        assertEquals("unchanged", values["model_name"])
        assertTrue(credentials.migrate(prefs, TEXT))
        assertEquals(values, prefs.all)
        assertNull(credentials.read(values + (TEXT.endpoint to "https://two.example"), TEXT))
        assertNull(credentials.read(values + (IMAGE.endpoint to endpoint), IMAGE))
        assertNull(testCredentials().read(values + ("api_key" to "stale"), TEXT))
        assertNull(credentials.read(values + (ModelCredentials.SEALED to "corrupt"), TEXT))
    }

    @Test fun migrationAndReplacementFailBeforeChangingSettingsIfVerificationFails() {
        prefs.edit().putString(TEXT.endpoint, endpoint).putString("api_key", "fixture").commit()
        val original = prefs.all
        val broken = ModelCredentials { create ->
            if (!create) throw IllegalStateException("unavailable")
            KeyGenerator.getInstance("AES").generateKey()
        }
        assertFalse(broken.migrate(prefs, TEXT))
        assertFalse(CloudModelSettings(prefs, broken).save(endpoint, "replacement", "updated", false))
        assertEquals(original, prefs.all)
        assertTrue(credentials.migrate(prefs, TEXT))
        assertEquals("fixture", credentials.read(prefs.all, TEXT))
    }

    @Test fun blankInputIsBoundToOriginAndRemovalIsExplicit() {
        val settings = CloudModelSettings(prefs, credentials)
        assertTrue(settings.save(endpoint, "fixture", "model", false))
        assertTrue(settings.hasKey)
        assertFalse(settings.migrationPending)
        assertEquals("fixture", settings.resolve("https://one.example:443/v2", ""))
        val original = prefs.all
        for (other in listOf("https://two.example", "https://one.example:8080", "http://one.example", "")) {
            assertNull(settings.resolve(other, ""))
            assertFalse(settings.save(other, "", "changed", false))
            assertEquals(original, prefs.all)
        }
        assertTrue(settings.save(endpoint, "", "updated", false))
        assertEquals("fixture", settings.resolve(endpoint, ""))
        assertTrue(settings.save(endpoint, "", "model", true))
        assertFalse(settings.hasKey)
        assertFalse(prefs.contains(ModelCredentials.SEALED))
    }
}
