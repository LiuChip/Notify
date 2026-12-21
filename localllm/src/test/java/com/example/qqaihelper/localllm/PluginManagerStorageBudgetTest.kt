package com.example.qqaihelper.localllm

import android.content.Context
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PluginManagerStorageBudgetTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val root get() = PluginManager.pluginsRoot(context)

    @Before fun clean() { root.deleteRecursively() }

    @Test fun expandedModelArchiveStopsAtConfiguredAppBudgetAndCleansStaging() {
        val bytes = pluginArchive()
        val installed = PluginManager.installFromZip(
            context, ByteArrayInputStream(bytes), bytes.size.toLong(), maxUncompressedBytes = 32,
        )
        assertNull(installed)
        assertEquals(emptyList<String>(), root.list()?.toList().orEmpty())
    }

    @Test fun modelArchiveWithinBudgetInstallsNormally() {
        val bytes = pluginArchive()
        val installed = PluginManager.installFromZip(
            context, ByteArrayInputStream(bytes), bytes.size.toLong(), maxUncompressedBytes = 4096,
        )
        assertNotNull(installed)
        assertEquals("fixture", installed?.id)
    }

    private fun pluginArchive(): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("plugin.json"))
            zip.write("""{"id":"fixture","name":"Fixture","version":"1.0","abi":"arm64-v8a","entry":"fixture.mnn"}""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("fixture.mnn"))
            zip.write(ByteArray(1024) { 7 })
            zip.closeEntry()
        }
        return output.toByteArray()
    }
}
