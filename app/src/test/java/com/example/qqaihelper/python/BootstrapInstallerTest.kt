package com.example.qqaihelper.python

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BootstrapInstallerTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun installsVerifiedDataAndReopensSameVersionWithoutReadingAsset() {
        val root = temporary.newFolder("termux")
        val bytes = archive("lib/python3/python314.zip", "pass".toByteArray())
        val installed = BootstrapInstaller(root).install(sha(bytes)) { bytes.inputStream() }
        assertEquals("pass", installed.resolve("lib/python3/python314.zip").readText())
        assertEquals(installed, BootstrapInstaller(root).install(sha(bytes)) { error("Reopened asset") })
        assertEquals(listOf(installed.name), root.list()!!.toList())
    }

    @Test fun rejectsMissingStandardLibraryBeforePublishingData() {
        val root = temporary.newFolder("termux")
        val bytes = archive("lib/python3/example.py", "pass".toByteArray())
        assertThrows(IOException::class.java) {
            BootstrapInstaller(root).install(sha(bytes)) { bytes.inputStream() }
        }
        assertTrue(root.list()!!.isEmpty())
    }

    @Test fun rejectsBadHashWithoutPublishingData() {
        val root = temporary.newFolder("termux")
        val bytes = archive("lib/python3/example.py", byteArrayOf(1))
        assertThrows(IOException::class.java) {
            BootstrapInstaller(root).install("0".repeat(64)) { bytes.inputStream() }
        }
        assertTrue(root.list()!!.isEmpty())
    }

    @Test fun rejectsTraversalAndRemovesStagingDirectory() {
        val root = temporary.newFolder("termux")
        val bytes = archive("lib/python3/../../../escape", byteArrayOf(1))
        assertThrows(IOException::class.java) {
            BootstrapInstaller(root).install(sha(bytes)) { bytes.inputStream() }
        }
        assertFalse(root.parentFile.resolve("escape").exists())
        assertTrue(root.list()!!.isEmpty())
    }

    @Test fun rejectsNativePayloadDisguisedAsData() {
        val root = temporary.newFolder("termux")
        val bytes = archive("lib/python3/example.py", byteArrayOf(0x7f, 0x45, 0x4c, 0x46))
        assertThrows(IOException::class.java) {
            BootstrapInstaller(root).install(sha(bytes)) { bytes.inputStream() }
        }
        assertTrue(root.list()!!.isEmpty())
    }

    @Test fun cleansInterruptedCopyAndCanRetry() {
        val root = temporary.newFolder("termux")
        val bytes = archive("lib/python3/python314.zip", byteArrayOf(1))
        val sha = sha(bytes)
        assertThrows(IOException::class.java) {
            BootstrapInstaller(root).install(sha) {
                object : ByteArrayInputStream(bytes) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int = throw IOException("Interrupted copy")
                }
            }
        }
        assertTrue(root.list()!!.isEmpty())
        assertTrue(BootstrapInstaller(root).install(sha) { bytes.inputStream() }.isDirectory)
    }

    private fun archive(path: String, data: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(path))
            zip.write(data)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("MANIFEST.sha256"))
            zip.write("${sha(data)}  $path\n".toByteArray())
            zip.closeEntry()
        }
    }.toByteArray()

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
