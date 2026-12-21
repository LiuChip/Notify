package com.example.qqaihelper.agent

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PackagedPythonRuntimeTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun absentRuntimeDoesNotCreateRuntimeDirectory() {
        val root = File(files.root, "runtime")
        val runtime = PackagedPythonRuntime(files.root, root) { name ->
            check(name == "bootstrap-arm64-v8a.zip.sha256")
            throw FileNotFoundException(name)
        }
        assertNull(runtime.open(emptyList()))
        assertFalse(root.exists())
    }

    @Test fun packagedDigestWithoutExecutableFailsWithoutReadingArchive() {
        val root = File(files.root, "runtime")
        val runtime = PackagedPythonRuntime(files.root, root) { name ->
            check(name == "bootstrap-arm64-v8a.zip.sha256")
            ("0".repeat(64) + "  bootstrap-arm64-v8a.zip\n").byteInputStream()
        }
        val failure = assertThrows(IOException::class.java) { runtime.open(emptyList()) }
        assertEquals("Missing or unusable packaged Python executable", failure.message)
        assertFalse(root.exists())
    }

    @Test fun installedExecutableWithoutDigestFailsWithoutReadingArchive() {
        files.newFile("libpython3.so").setExecutable(true)
        val runtime = PackagedPythonRuntime(files.root, File(files.root, "runtime")) { name ->
            check(name == "bootstrap-arm64-v8a.zip.sha256")
            throw FileNotFoundException(name)
        }
        val failure = assertThrows(IOException::class.java) { runtime.open(emptyList()) }
        assertEquals("Missing packaged Python checksum record", failure.message)
    }

    @Test fun verifiedArchiveProvidesLibraryToAllowlistedScript() = runBlocking {
        assumeFalse("The packaged Android ELF interpreter cannot execute on a Windows host",
            System.getProperty("os.name").startsWith("Windows", ignoreCase = true))
        val executable = files.newFile("libpython3.so").apply {
            writeText("#!/bin/sh\n[ -f \"\$PYTHONHOME/lib/python3/python314.zip\" ] || exit 7\nprintf '%s' \"\$PYTHONPATH\"\n")
        }
        assertTrue(executable.setExecutable(true))
        val script = files.newFile("organize.py")
        val unlisted = files.newFile("other.py")
        val root = File(files.root, "runtime")
        val archiveName = "bootstrap-arm64-v8a.zip"
        val bytes = ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                for (entry in listOf("MANIFEST.sha256", "lib/python3/python314.zip")) {
                    zip.putNextEntry(ZipEntry(entry))
                    zip.write("test fixture".toByteArray())
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val dependencyBytes = ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry("pypdf/__init__.py")); zip.write("pass\n".toByteArray()); zip.closeEntry()
            }
        }.toByteArray()
        val dependencyDigest = MessageDigest.getInstance("SHA-256").digest(dependencyBytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val loader = PackagedPythonRuntime(files.root, root) { name ->
            when (name) {
                "$archiveName.sha256" -> "$digest  $archiveName\n".byteInputStream()
                archiveName -> bytes.inputStream()
                "python-dependencies.zip" -> dependencyBytes.inputStream()
                else -> error("Unexpected asset read: $name")
            }
        }
        loader.documentDependenciesSha256 = dependencyDigest
        val runner = checkNotNull(loader.open(listOf(script)))
        val libraryRoot = File(root, "$digest/lib/python3")
        val packageHash = dependencyDigest
        val expectedPath = listOf(
            File(libraryRoot, "python314.zip"),
            File(libraryRoot, "site-packages"),
            File(root, "document-python-packages/$packageHash"),
        )
            .joinToString(File.pathSeparator) { it.absolutePath }
        assertEquals(PythonResult.Completed(0, expectedPath, ""),
            runner.run(listOf("python3", script.absolutePath), 5_000))
        assertEquals(PythonResult.Unavailable, runner.run(listOf("python3", unlisted.absolutePath), 5_000))
    }

    @Test fun checksumMismatchAbortsBeforeRunnerCreation() {
        files.newFile("libpython3.so").setExecutable(true)
        val runtime = PackagedPythonRuntime(files.root, File(files.root, "runtime")) { name ->
            when (name) {
                "bootstrap-arm64-v8a.zip.sha256" -> ("0".repeat(64) + "  bootstrap-arm64-v8a.zip\n").byteInputStream()
                "bootstrap-arm64-v8a.zip" -> "invalid archive".byteInputStream()
                else -> error("Unexpected asset read")
            }
        }
        assertThrows(IOException::class.java) { runtime.open(emptyList()) }
    }
}
