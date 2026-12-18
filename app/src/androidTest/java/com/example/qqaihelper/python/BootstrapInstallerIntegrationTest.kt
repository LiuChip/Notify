package com.example.qqaihelper.python

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BootstrapInstallerIntegrationTest {
    @Test fun publishesVerifiedDataAndLeavesNoStagingDirectoryOnDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.filesDir.toPath(), "bootstrap-test-").toFile()
        try {
            val payload = "pass\n".toByteArray()
            val path = "lib/python3/python314.zip"
            val archive = ByteArrayOutputStream().also { buffer ->
                ZipOutputStream(buffer).use { zip ->
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(payload)
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("MANIFEST.sha256"))
                    zip.write("${sha256(payload)}  $path\n".toByteArray())
                    zip.closeEntry()
                }
            }.toByteArray()
            val installer = BootstrapInstaller(root)
            assertThrows(IOException::class.java) {
                installer.install("0".repeat(64)) { archive.inputStream() }
            }
            assertTrue(root.list()!!.isEmpty())

            val digest = sha256(archive)
            val installed = installer.install(digest) { archive.inputStream() }
            assertEquals(root.resolve(digest), installed)
            assertEquals("pass\n", installed.resolve(path).readText())
            assertEquals(listOf(digest), root.list()!!.toList())
            assertEquals(installed, BootstrapInstaller(root).install(digest) { error("Opened asset twice") })
        } finally {
            check(root.deleteRecursively())
        }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
