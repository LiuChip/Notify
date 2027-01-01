package com.example.qqaihelper.ui

import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ActivityScenario
import com.example.qqaihelper.ai.ChatDialect
import com.example.qqaihelper.ai.DiscoveredModel
import com.example.qqaihelper.ai.ModelCapabilitiesStore
import com.example.qqaihelper.ai.ProviderCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.robolectric.shadows.ShadowDialog
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.ModelEndpointActivity
import com.example.qqaihelper.R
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
class ModelEndpointCapabilitiesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun noKeyOptionIsVisibleOnlyForDeviceHttpAndResetsWhenThePortChanges() {
        val prefs = context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        try {
            ActivityScenario.launch(ModelEndpointActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val option = activity.findViewById<CheckBox>(R.id.deviceModelKeyless)
                    val endpoint = activity.findViewById<EditText>(R.id.modelEndpointUrl)
                    val key = activity.findViewById<EditText>(R.id.modelEndpointKey)
                    assertEquals(View.GONE, option.visibility)
                    endpoint.setText("http://localhost:8123/v1")
                    assertEquals(View.VISIBLE, option.visibility)
                    assertFalse(option.isChecked)
                    option.performClick()
                    assertFalse(key.isEnabled)
                    endpoint.setText("http://localhost:8124/v1")
                    assertFalse(option.isChecked)
                    assertTrue(key.isEnabled)
                    endpoint.setText("http://localhost.example/v1")
                    assertEquals(View.GONE, option.visibility)
                }
            }
        } finally {
            prefs.edit().clear().commit()
        }
    }

    @Test fun mediaCapabilitiesRequireExplicitEndpointOptInAndPersistWhenSaved() {
        val prefs = context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        try {
            ActivityScenario.launch(ModelEndpointActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val images = activity.findViewById<com.google.android.material.checkbox.MaterialCheckBox>(R.id.modelEndpointImageInput)
                    val files = activity.findViewById<com.google.android.material.checkbox.MaterialCheckBox>(R.id.modelEndpointFileInput)
                    assertFalse(images.isChecked)
                    assertFalse(files.isChecked)
                    images.isChecked = true
                    files.isChecked = true
                    activity.findViewById<android.view.View>(R.id.modelEndpointSave).performClick()
                }
            }
            assertTrue(com.example.qqaihelper.ai.ModelCapabilitiesStore(prefs).resolve().imageInput)
            assertTrue(com.example.qqaihelper.ai.ModelCapabilitiesStore(prefs).resolve().fileInput)
        } finally {
            prefs.edit().clear().commit()
        }
    }

    @Test fun catalogMetadataAndOverridesStaySeparateAndNeverGrantMediaPermission() = withEndpoint { store ->
        val metadata = ProviderCapabilities(
            imageInput = true, fileInput = true, toolCalling = true, streaming = false,
            contextTokens = 8192, outputTokens = 2048,
        )
        selectModel(DiscoveredModel("qa", "catalog", metadata))
        val report = findViewById<TextView>(R.id.modelEndpointDetected)
        assertTrue(report.text.contains("8192"))
        assertFalse(findViewById<CheckBox>(R.id.modelEndpointImageInput).isChecked)
        assertFalse(findViewById<CheckBox>(R.id.modelEndpointFileInput).isChecked)
        choose(R.id.modelEndpointTools, 2)
        choose(R.id.modelEndpointStreaming, 1)
        choose(R.id.modelEndpointDialect, 2)
        findViewById<EditText>(R.id.modelEndpointOutputTokens).setText("512")
        findViewById<View>(R.id.modelEndpointSave).performClick()
        assertEquals(metadata, store.detected())
        assertEquals(metadata.copy(
            imageInput = false, fileInput = false, toolCalling = false, streaming = true,
            dialect = ChatDialect.REASONING, outputTokens = 512,
        ), store.resolve())
    }

    @Test fun matchingExplicitChoiceSurvivesANewCatalogDeclaration() {
        val prefs = context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().putString(AiOptionsActivity.KEY_MODEL_NAME, "qa").commit()
        val store = ModelCapabilitiesStore(prefs)
        val detected = ProviderCapabilities(toolCalling = false, streaming = true)
        store.save(detected, detected, setOf("toolCalling"))
        try {
            ActivityScenario.launch(ModelEndpointActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val refreshed = detected.copy(toolCalling = true, streaming = false)
                    activity.selectModel(DiscoveredModel("qa", "catalog", refreshed))
                    activity.findViewById<View>(R.id.modelEndpointSave).performClick()
                    assertEquals(refreshed, store.detected())
                    assertEquals(refreshed.copy(toolCalling = false), store.resolve())
                    assertEquals(setOf("toolCalling"), store.overrides())
                }
            }
        } finally {
            prefs.edit().clear().commit()
        }
    }

    @Test fun changingAnyIdentityFieldDropsBothCatalogAndUserChoices() = withEndpoint { store ->
        val images = findViewById<CheckBox>(R.id.modelEndpointImageInput)
        val output = findViewById<EditText>(R.id.modelEndpointOutputTokens)
        val metadata = ProviderCapabilities(contextTokens = 4096, toolCalling = true)
        listOf(R.id.modelEndpointModel, R.id.modelEndpointUrl, R.id.modelEndpointKey).forEach { field ->
            selectModel(DiscoveredModel("qa", "catalog", metadata))
            images.isChecked = true
            output.setText("512")
            findViewById<EditText>(field).setText("changed")
            assertFalse(images.isChecked)
            assertTrue(output.text.isEmpty())
            assertEquals(getString(R.string.cap_no_metadata), findViewById<TextView>(R.id.modelEndpointDetected).text.toString())
        }
        assertNull(store.detected())
    }

    @Test fun invalidLimitsDoNotPartiallyWriteEndpointSettings() = withEndpoint { store ->
        val metadata = ProviderCapabilities(contextTokens = 4096)
        selectModel(DiscoveredModel("qa", "catalog", metadata))
        val output = findViewById<EditText>(R.id.modelEndpointOutputTokens)
        val save = findViewById<View>(R.id.modelEndpointSave)
        listOf("0", "4096", "99999999999").forEach { invalid ->
            output.setText(invalid)
            save.performClick()
            assertNotNull(output.error)
            assertFalse(isFinishing)
            assertNull(store.detected())
            assertFalse(getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
                .contains(AiOptionsActivity.KEY_MODEL_NAME))
        }
        output.setText("1024")
        save.performClick()
        assertEquals(metadata.copy(outputTokens = 1024), store.resolve())
    }

    private fun ModelEndpointActivity.choose(id: Int, position: Int) {
        findViewById<View>(id).performClick()
        val list = (ShadowDialog.getLatestDialog() as AlertDialog).listView
        val adapter = list.adapter
        assertTrue(list.performItemClick(adapter.getView(position, null, list), position, adapter.getItemId(position)))
    }

    private fun withEndpoint(block: ModelEndpointActivity.(ModelCapabilitiesStore) -> Unit) {
        val prefs = context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        try {
            ActivityScenario.launch(ModelEndpointActivity::class.java).use { scenario ->
                scenario.onActivity { it.block(ModelCapabilitiesStore(prefs)) }
            }
        } finally {
            prefs.edit().clear().commit()
        }
    }
}
