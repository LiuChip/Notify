package com.example.qqaihelper.ai

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class ImageModelSettingsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val legacy get() = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
    private val image get() = context.getSharedPreferences("image_model_settings", Context.MODE_PRIVATE)
    private val credentials = testCredentials()
    private val settings get() = ImageModelSettings(context, credentials)

    @Before fun seedLegacy() {
        legacy.edit().clear().putString("api_url", "https://text.example/v1/chat/completions")
            .putString("api_key", "text-key").putString("model_name", "text-model").commit()
    }

    @After fun clearPrefs() {
        legacy.edit().clear().commit()
        image.edit().clear().commit()
    }

    @Test fun emptyImagePreferencesInheritTheCloudTriple() {
        val endpoint = ready(settings)
        assertEquals("https://text.example:443", endpoint.displayDestination)
        assertEquals("Bearer text-key", endpoint.request("".toRequestBody()).header("Authorization"))
        assertEquals("text-model", endpoint.requestModel)
        assertTrue(image.all.isEmpty())
    }

    @Test fun inheritedLoopbackAndIndependentKeylessImageServicesKeepTheirOwnCredentials() {
        legacy.edit().putString("api_url", "http://127.0.0.1:8080/v1/chat/completions").commit()
        val inherited = ready(settings)
        assertEquals("http://127.0.0.1:8080", inherited.displayDestination)
        assertEquals("Bearer text-key", inherited.request("".toRequestBody()).header("Authorization"))
        assertTrue(settings.saveExplicit("http://localhost:8123/v1", "", "image", keyless = true))
        assertTrue(settings.formState().keyless)
        assertEquals(null, ready(settings).request("".toRequestBody()).header("Authorization"))
        assertFalse(settings.saveExplicit("https://example.test", "", "image", keyless = true))
        image.edit().putString("endpoint", "http://localhost:8124/v1").commit()
        assertEquals(ImageModelSettings.Resolution.InvalidConfiguration, settings.resolve())
    }

    @Test fun inheritedRemoteHttpIsUnavailableWithoutRewritingTextPrefs() {
        for (url in listOf("http://localhost.example/v1/chat/completions", "http://text.example/v1/chat/completions")) {
            legacy.edit().putString("api_url", url).commit()
            val before = legacy.all
            assertEquals(ImageModelSettings.Resolution.InvalidConfiguration, settings.resolve())
            assertEquals(before, legacy.all)
        }
    }

    @Test fun localModeCannotFallThroughToSavedCloudSettings() {
        legacy.edit().putBoolean("local_model_enabled", true).commit()
        assertEquals(ImageModelSettings.Resolution.InheritedLocalUnsupported, settings.resolve())
    }

    @Test fun explicitSnapshotIsIndependentOfLocalPreferencesAndOfSubsequentEdits() {
        legacy.edit().putBoolean("local_model_enabled", true).commit()
        val before = legacy.all
        assertTrue(settings.saveExplicit("https://one.example:9443/chat", "image-one", "model-one"))
        val one = ready(withoutLegacyReads())
        assertTrue(settings.saveExplicit("https://two.example/chat", "image-two", "model-two"))
        assertEquals("https://one.example:9443", one.displayDestination)
        val request = one.request("".toRequestBody())
        assertEquals("https://one.example:9443/chat", request.url.toString())
        assertEquals("Bearer image-one", request.header("Authorization"))
        assertEquals("model-one", one.requestModel)
        assertEquals("https://two.example:443", ready(settings).displayDestination)
        assertEquals(before, legacy.all) // Historical exporter enumerates only this map.
    }

    @Test fun missingBlankInvalidAndMistypedExplicitFieldsNeverFallBack() {
        for (missing in listOf("endpoint", "api_key", "model")) {
            putRawExplicit().remove(missing).commit()
            assertInvalidWithoutLegacy()
            putRawExplicit().putString(missing, " ").commit()
            assertInvalidWithoutLegacy()
            putRawExplicit().putInt(missing, 12).commit()
            assertInvalidWithoutLegacy()
        }
        putRawExplicit().putString("endpoint", "http://image.example/chat").commit()
        assertInvalidWithoutLegacy()
        putRawExplicit().putString("api_key", "malformed\nkey").commit()
        assertInvalidWithoutLegacy()
    }

    @Test fun partialUnknownAndMistypedModeNeverFallBack() {
        putRawExplicit().remove("mode").commit()
        assertInvalidWithoutLegacy()
        putRawExplicit().putString("mode", "unknown").commit()
        assertInvalidWithoutLegacy()
        putRawExplicit().putBoolean("mode", true).commit()
        assertInvalidWithoutLegacy()
    }

    @Test fun invalidSaveDoesNotMutateExistingImageSettings() {
        assertTrue(settings.saveExplicit("https://image.example/chat", "image-key", "image-model"))
        val before = image.all
        assertFalse(settings.saveExplicit("https://alice@image.example/chat", "other", "other"))
        assertEquals(before, image.all)
    }

    @Test fun blankKeyCanRetainOnlyTheExplicitExistingCredential() {
        assertFalse(settings.saveExplicit("https://image.example/chat", "", "image-model"))
        assertTrue(settings.saveExplicit("https://image.example/chat", "image-key", "image-model"))
        assertTrue(settings.saveExplicit("https://image.example/new-path", "", "updated-model"))
        assertFalse(settings.saveExplicit("https://different.example/chat", "", "updated-model"))
        assertFalse(settings.saveExplicit("https://image.example:8443/chat", "", "updated-model"))
        val endpoint = ready(settings)
        assertEquals("Bearer image-key", endpoint.request("".toRequestBody()).header("Authorization"))
        assertEquals("updated-model", endpoint.requestModel)
    }

    @Test fun switchingToInheritClearsAllDedicatedCredentials() {
        assertTrue(settings.saveExplicit("https://image.example/chat", "image-key", "image-model"))
        settings.saveInherit()
        assertTrue(image.all.isEmpty())
        assertEquals("text-model", ready(settings).requestModel)
    }

    private fun putRawExplicit() = image.edit().clear().putString("mode", "explicit")
        .putString("endpoint", "https://image.example/chat").putString("api_key", "image-key")
        .putString("model", "image-model")

    private fun ready(source: ImageModelSettings) = (source.resolve() as ImageModelSettings.Resolution.Ready).endpoint

    private fun assertInvalidWithoutLegacy() = assertEquals(
        ImageModelSettings.Resolution.InvalidConfiguration, withoutLegacyReads().resolve(),
    )

    private fun withoutLegacyReads() = ImageModelSettings(object : ContextWrapper(context) {
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            check(name != "app_settings") { "Explicit resolution must not read text settings" }
            return super.getSharedPreferences(name, mode)
        }
    }, credentials)
}
