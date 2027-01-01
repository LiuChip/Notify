package com.example.qqaihelper.ui

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.ModelEndpointActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.ai.ModelCapabilitiesStore
import com.example.qqaihelper.ai.ModelServices
import com.example.qqaihelper.ai.ProviderCapabilities
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelServiceFormTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val services = ModelServices(context)

    @Test fun rejectsBlankLongAndDuplicateNamesBeforeWritingAnyServiceValues() {
        val originalId = services.defaultId
        assertTrue(services.save(originalId, "Personal", "http://localhost:8010/v1", "", "same",
            false, true, ProviderCapabilities.TEXT_ONLY, null, null, null))
        val newId = services.newId()
        edit(newId) {
            val name = field(R.id.modelEndpointName)
            assertTrue(name.text.isEmpty())
            val endpoint = field(R.id.modelEndpointUrl)
            assertTrue(endpoint.text.isEmpty())
            assertEquals(InputType.TYPE_TEXT_VARIATION_URI, endpoint.inputType and InputType.TYPE_MASK_VARIATION)
            localService("http://localhost:8123/v1")
            for (invalid in listOf("  ", "x".repeat(41), "  Personal ")) {
                name.setText(invalid)
                findViewById<View>(R.id.modelEndpointSave).performClick()
                assertNotNull(name.error)
                assertFalse(isFinishing)
                assertFalse(services.preferences(newId).contains(AiOptionsActivity.KEY_API_URL))
            }
            name.setText("  Lab  ")
            findViewById<View>(R.id.modelEndpointSave).performClick()
            assertTrue(isFinishing)
        }
        assertEquals("Lab", services.name(newId))
        assertEquals("Personal", services.name(originalId))
        assertEquals("http://localhost:8010/v1", services.preferences(originalId).getString(AiOptionsActivity.KEY_API_URL, null))
        assertEquals("http://localhost:8123/v1", services.preferences(newId).getString(AiOptionsActivity.KEY_API_URL, null))
    }

    @Test fun explicitCreationRequiresAnEndpointCredentialChoiceAndModel() {
        val id = services.newId()
        edit(id) {
            val save = findViewById<View>(R.id.modelEndpointSave)
            field(R.id.modelEndpointName).setText("Library")
            save.performClick()
            assertNotNull(field(R.id.modelEndpointUrl).error)
            field(R.id.modelEndpointUrl).setText("http://localhost:8012/v1")
            save.performClick()
            assertNotNull(field(R.id.modelEndpointKey).error)
            findViewById<CheckBox>(R.id.deviceModelKeyless).performClick()
            save.performClick()
            assertNotNull(field(R.id.modelEndpointModel).error)
            assertFalse(isFinishing)
        }
        assertTrue(services.name(id).isBlank())
    }

    @Test fun reopeningAndRenamingServiceKeepsMediaConsentAndNoKeyChoice() {
        val id = services.newId()
        edit(id) {
            field(R.id.modelEndpointName).setText("Home")
            localService("http://localhost:8012/v1")
            findViewById<CheckBox>(R.id.modelEndpointImageInput).isChecked = true
            findViewById<View>(R.id.modelEndpointSave).performClick()
        }
        edit(id) {
            assertEquals("Home", field(R.id.modelEndpointName).text.toString())
            assertEquals("same", field(R.id.modelEndpointModel).text.toString())
            assertTrue(field(R.id.modelEndpointKey).text.isEmpty())
            assertTrue(findViewById<CheckBox>(R.id.deviceModelKeyless).isChecked)
            field(R.id.modelEndpointName).setText("New home")
            assertTrue(findViewById<CheckBox>(R.id.modelEndpointImageInput).isChecked)
            findViewById<View>(R.id.modelEndpointSave).performClick()
        }
        assertEquals("New home", services.name(id))
        assertTrue(ModelCapabilitiesStore(services.preferences(id)).resolve().imageInput)
    }

    @Test fun discardingAnUnsavedNameDoesNotRegisterAService() {
        val id = services.newId()
        edit(id) {
            field(R.id.modelEndpointName).setText("Temporary")
            onBackPressedDispatcher.onBackPressed()
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(isFinishing)
        }
        assertTrue(services.name(id).isBlank())
    }

    @Test fun discoveryIsScopedToTheServiceAndSurvivesOnlyEditsToNameAndModel() {
        MockWebServer().use { server ->
            server.start()
            for (changeEndpoint in listOf(false, true)) {
                val id = services.newId()
                server.enqueue(MockResponse().setBody("""{"data":[{"id":"catalog"}]}"""))
                edit(id) {
                    field(R.id.modelEndpointName).setText("Draft")
                    localService(server.url("/v1").toString())
                    val discover = findViewById<View>(R.id.modelEndpointDiscoverModels)
                    discover.performClick()
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                    while (!discover.isEnabled && System.nanoTime() < deadline) {
                        shadowOf(Looper.getMainLooper()).idle()
                        Thread.sleep(10)
                    }
                    assertTrue(discover.isEnabled)
                    val dialog = ShadowDialog.getLatestDialog() as AlertDialog
                    assertTrue(dialog.isShowing)
                    dialog.dismiss()
                    assertTrue(services.name(id).isBlank())
                    if (changeEndpoint) localService(server.url("/v2").toString())
                    field(R.id.modelEndpointName).setText(if (changeEndpoint) "Second" else "First")
                    field(R.id.modelEndpointModel).setText("manual")
                    findViewById<View>(R.id.modelEndpointSave).performClick()
                }
                val request = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                assertNull(request.getHeader("Authorization"))
                assertEquals("/v1/models", request.path)
                val expected = if (changeEndpoint) setOf("manual") else setOf("manual", "catalog")
                assertEquals(expected, services.models().filter { it.serviceId == id }.map { it.model }.toSet())
            }
        }
    }

    private fun edit(id: String, block: ModelEndpointActivity.() -> Unit) {
        val intent = Intent(context, ModelEndpointActivity::class.java).putExtra(ModelServices.EXTRA_ID, id)
        ActivityScenario.launch<ModelEndpointActivity>(intent).use { scenario ->
            scenario.onActivity { it.block() }
        }
    }

    private fun ModelEndpointActivity.field(id: Int) = findViewById<EditText>(id)

    private fun ModelEndpointActivity.localService(url: String) {
        field(R.id.modelEndpointUrl).setText(url)
        findViewById<CheckBox>(R.id.deviceModelKeyless).performClick()
        field(R.id.modelEndpointModel).setText("same")
    }
}
