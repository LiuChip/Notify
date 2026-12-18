package com.example.qqaihelper.localllm

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class InferenceConfigTest {
    @get:Rule val folder = TemporaryFolder()

    private fun plugin(): PluginManager.PluginInfo {
        val dir = File(folder.newFolder(), ".")
        val plugin = PluginManager.PluginInfo("qwen2.5-1.5b-mnn", "QA", "1.0.0", "arm64-v8a",
            "mnn-llm-3.6.1", PluginManager.DEFAULT_ENTRY, dir)
        plugin.configFile.parentFile!!.mkdirs()
        plugin.configFile.writeText("""
        {
            "llm_model": "llm.mnn",
            "llm_weight": "llm.mnn.weight",
            "backend_type": "cpu",
            "thread_num": 4,
            "precision": "low",
            "memory": "low"
        }""".trimIndent())
        return plugin
    }

    @Test fun stockConfigUsesSiblingAndCleansUpAfterLoadFailure() {
        val plugin = plugin()
        val original = plugin.configFile.readText()
        var temporary: File? = null
        assertThrows(IllegalStateException::class.java) {
            withInferenceConfig(plugin) { file ->
                temporary = file
                assertNotEquals(plugin.configFile, file)
                assertEquals(plugin.configFile.parentFile, file.parentFile)
                val config = JSONObject(file.readText())
                assertEquals("greedy", config.getString("sampler_type"))
                assertFalse(config.getBoolean("use_template"))
                assertEquals("llm.mnn.weight", config.getString("llm_weight"))
                error("load failed")
            }
        }
        assertFalse(requireNotNull(temporary).exists())
        assertEquals(original, plugin.configFile.readText())
    }

    @Test fun customConfigAndOtherVersionsKeepOriginalPath() {
        val plugin = plugin()
        withInferenceConfig(plugin.copy(version = "2")) { assertEquals(plugin.configFile, it); true }
        val custom = JSONObject(plugin.configFile.readText()).put("thread_num", 2)
        for (settings in listOf(custom.toString(), custom.put("sampler_type", "mixed").toString())) {
            plugin.configFile.writeText(settings)
            withInferenceConfig(plugin) { assertEquals(plugin.configFile, it); true }
            assertEquals(settings, plugin.configFile.readText())
        }
    }
}
