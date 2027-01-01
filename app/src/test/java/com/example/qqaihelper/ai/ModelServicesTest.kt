package com.example.qqaihelper.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.AiOptionsActivity
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelServicesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root = context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
    private val vault = testCredentials()
    private val services = ModelServices(context, vault)
    private val first = ModelServices.ORIGINAL
    private val second = services.newId()
    private val a = MockWebServer()
    private val b = MockWebServer()
    private val provider = ModelProvider(root, object : LocalRuntime {
        override fun currentPluginId() = null
        override fun start(port: Int) = false
        override fun stop() = Unit
        override fun endpoint(port: Int) = error("no plugin")
    }, vault, services)

    @Before fun prepare() {
        root.edit().clear().commit()
        a.start()
        b.start()
    }

    @After fun close() {
        a.shutdown()
        b.shutdown()
        services.preferences(second).edit().clear().commit()
        context.getSharedPreferences("image_model_settings", 0).edit().clear().commit()
        root.edit().clear().commit()
    }

    private fun add(id: String, name: String, secret: String, catalog: List<DiscoveredModel>? = null): Boolean =
        services.save(id, name, (if (id == first) a else b).url("/v1").toString(), secret,
            "same", false, false, ProviderCapabilities(imageInput = id == first), null, null, catalog)

    @Test fun installedBindingsAndCapabilitiesSurviveInPlaceUpgradeAndDefaultChange() {
        root.edit().putString("api_key", "original-secret").putString("api_url", a.url("/v1").toString())
            .putString("model_name", "same").commit()
        val legacy = ModelBindingStore(root)
        assertTrue(legacy.bind("organizer", "old-bound-model", legacy.fingerprint()))
        ModelCapabilitiesStore(root).save(ProviderCapabilities(fileInput = true))
        val before = root.all
        assertEquals(first, services.list().single().id)
        assertEquals(before, root.all)
        assertTrue(vault.migrate(root, ModelCredentials.Slot.TEXT))
        val migrated = root.all
        assertTrue(vault.migrate(root, ModelCredentials.Slot.TEXT))
        assertEquals(migrated, root.all)
        assertTrue(services.capabilities(null).fileInput)
        assertTrue(add(second, "课题组", "group-secret"))
        assertTrue(services.setDefault(second))
        val reopened = ModelServices(context, vault)
        assertEquals(second, reopened.primary()!!.serviceId)
        assertEquals(first, reopened.taskModel("organizer")!!.serviceId)
        assertEquals("old-bound-model", reopened.taskModel("organizer")!!.model)
        assertFalse(reopened.capabilities(null).fileInput)
        assertEquals("original-secret", vault.read(reopened.snapshot("organizer", null, false), ModelCredentials.Slot.TEXT))
        assertFalse(root.all.values.contains("original-secret"))
        assertFalse(root.all.values.contains("group-secret"))
        assertFalse(services.preferences(second).all.values.contains("group-secret"))
    }

    @Test fun sameNameModelsKeepDifferentCredentialsAcrossEveryTaskAndDefaultSwitch() = runBlocking {
        assertTrue(add(first, "个人", "first-secret"))
        assertTrue(add(second, "课题组", "second-secret"))
        val selected = services.models().single { it.serviceId == second }
        assertTrue(add(second, "重命名", ""))
        assertEquals("重命名", services.find(second, "same", selected.identity)!!.name)
        assertFalse(add(second, " 个人 ", ""))
        for (purpose in ModelBindingStore.purposes) {
            assertTrue(services.bind(purpose, selected))
            b.enqueue(ok())
            assertEquals("ok", provider.createClient(purpose).complete("s", "u", 5000))
            val request = b.takeRequest()
            assertEquals("Bearer second-secret", request.getHeader("Authorization"))
            assertEquals("same", JSONObject(request.body.readUtf8()).getString("model"))
        }
        assertEquals(0, a.requestCount)
        assertTrue(services.bind("notification", null))
        a.enqueue(ok())
        assertEquals("ok", provider.createClient("notification").complete("s", "u", 5000))
        assertEquals("Bearer first-secret", a.takeRequest().getHeader("Authorization"))
        assertFalse(services.remove(first))
        assertTrue(services.remove(second))
        assertNull(services.taskModel("analysis"))
        assertNotNull(services.taskLabel("analysis"))
        assertThrows(LlmException::class.java) { provider.createClient("analysis") }
        assertThrows(LlmException::class.java) { provider.createClient("agent_chat", selected = selected) }
        assertEquals(1, a.requestCount)
    }

    @Test fun rotateCredentialsInvalidatesReferencesAndOnlyThatGroupsCatalog() {
        val info = ProviderCapabilities(fileInput = true, imageInput = true, outputTokens = 700)
        val entries = listOf(DiscoveredModel("same", "test"), DiscoveredModel("other", "test", info))
        assertTrue(add(first, "个人", "first-secret", entries))
        assertTrue(add(second, "课题组", "second-secret", entries))
        val model = services.models().single { it.serviceId == second && it.model == "other" }
        assertTrue(services.bind("analysis", model))
        assertEquals(info.copy(fileInput = false, imageInput = false), services.capabilities(model))
        assertTrue(add(second, "课题组", "new-secret"))
        assertNull(services.find(second, model.model, model.identity))
        assertNull(services.taskModel("analysis"))
        assertEquals(2, services.models().count { it.serviceId == first })
        assertEquals(1, services.models().count { it.serviceId == second })
        assertFalse(services.bind("analysis", model))
        assertThrows(LlmException::class.java) { provider.createClient("analysis") }
        assertEquals(0, a.requestCount + b.requestCount)
    }

    @Test fun directoryRefreshInvalidatesOnlyMissingTaskAndLeavesOtherAccountUntouched() {
        val catalog = listOf(DiscoveredModel("old", "test"))
        assertTrue(add(first, "个人", "first-secret", catalog))
        assertTrue(add(second, "课题组", "second-secret", catalog))
        val old = services.models().filter { it.model == "old" }.associateBy { it.serviceId }
        assertTrue(services.bind("analysis", old.getValue(first)))
        assertTrue(services.bind("organizer", old.getValue(second)))
        assertTrue(add(second, "课题组", "", emptyList()))
        assertNotNull(services.taskModel("analysis"))
        assertNull(services.taskModel("organizer"))
        assertThrows(LlmException::class.java) { provider.createClient("organizer") }
    }

    @Test fun failedKeyReadOrReconfigurationCannotSendToDefaultOrOverwriteAWorkingGroup() {
        assertTrue(add(first, "个人", "first-secret"))
        assertTrue(add(second, "课题组", "second-secret"))
        val before = services.preferences(second).all
        val locked = ModelServices(context, ModelCredentials { null })
        assertFalse(locked.save(second, "不应保存", b.url("/v1").toString(), "", "wrong", false, false,
            ProviderCapabilities.TEXT_ONLY, null, null, null))
        assertEquals(before, services.preferences(second).all)
        val target = services.models().single { it.serviceId == second }
        val values = locked.snapshot("agent_chat", target, false)
        assertNull(ModelCredentials { null }.requestKey(values, ModelCredentials.Slot.TEXT))
        assertEquals("second-secret", vault.requestKey(values, ModelCredentials.Slot.TEXT))
        assertEquals(first, services.defaultId)
    }

    @Test fun inheritedVisionTracksDefaultButExplicitVisionDoesNot() {
        assertTrue(add(first, "个人", "first-secret"))
        assertTrue(add(second, "课题组", "second-secret"))
        val vision = ImageModelSettings(context, vault)
        fun host() = (vision.resolve() as ImageModelSettings.Resolution.Ready).endpoint.requestUrl.port
        assertEquals(a.port, host())
        assertTrue(services.setDefault(second))
        assertEquals(b.port, host())
        assertTrue(vision.saveExplicit(a.url("/v1").toString(), "image-secret", "vision"))
        assertEquals(a.port, host())
        assertTrue(services.remove(first))
        assertEquals(a.port, host())
        assertEquals(second, services.primary()!!.serviceId)
        assertThrows(LlmException::class.java) { provider.createClient("agent_chat", requireLocal = true) }
    }

    private fun ok() = MockResponse().setBody("""{"choices":[{"message":{"content":"ok"}}]}""")
}
