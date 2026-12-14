package com.example.qqaihelper.python

import java.io.File
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PythonDependencyInstallerTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun installsVerifiedPurePythonFilesAndUsesCachedDigestDirectory() {
        val root = temporary.newFolder("packages")
        val bytes = archive("pypdf/__init__.py" to "pass\n".toByteArray(), "pypdf-7.1.0.dist-info/licenses/LICENSE" to "license".toByteArray())
        val hash = sha(bytes)
        val installed = PythonDependencyInstaller(root).install(hash) { bytes.inputStream() }
        assertEquals("pass\n", installed.resolve("pypdf/__init__.py").readText())
        assertEquals("license", installed.resolve("pypdf-7.1.0.dist-info/licenses/LICENSE").readText())
        assertEquals(installed, PythonDependencyInstaller(root).install(hash) { error("must reuse verified install") })
    }

    @Test fun installsActualDocumentAssetIncludingEtXmlfileLicense() {
        val archive = File("src/main/assets/python-dependencies.zip")
        val installed = PythonDependencyInstaller(temporary.newFolder()).install(sha(archive.readBytes())) {
            archive.inputStream()
        }
        assertTrue(installed.resolve("et_xmlfile-2.0.0.dist-info/LICENCE.python").length() > 0)
        for (module in listOf("openpyxl", "et_xmlfile", "pypdf", "defusedxml")) {
            assertTrue(installed.resolve("$module/__init__.py").isFile)
        }
    }

    @Test fun rejectsHashMismatchAndCleansStaging() {
        val root = temporary.newFolder("packages")
        val bytes = archive("mod.py" to byteArrayOf(1))
        assertThrows(IOException::class.java) { PythonDependencyInstaller(root).install("0".repeat(64)) { bytes.inputStream() } }
        assertTrue(root.list()!!.isEmpty())
    }

    @Test fun rejectsTraversalDuplicateNativeAndUnexpectedFiles() {
        val cases = listOf(
            archive("../escape.py" to byteArrayOf(1)),
            archive("mod.py" to byteArrayOf(0x7f, 0x45, 0x4c, 0x46)),
            archive("mod/LICENCE.python" to byteArrayOf(1)),
            archive("native.so" to byteArrayOf(1)),
        )
        cases.forEachIndexed { index, bytes ->
            val root = temporary.newFolder("reject-$index")
            assertThrows(IOException::class.java) { PythonDependencyInstaller(root).install(sha(bytes)) { bytes.inputStream() } }
            assertTrue(root.list()!!.isEmpty())
            assertFalse(root.parentFile.resolve("escape.py").exists())
        }
    }

    private fun archive(vararg entries: Pair<String, ByteArray>) = ByteArrayOutputStream().also { buffer ->
        ZipOutputStream(buffer).use { zip -> entries.forEach { (name, bytes) ->
            zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
        } }
    }.toByteArray()

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
