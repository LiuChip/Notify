package com.example.qqaihelper.agent

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PackagedPythonRuntimeTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun missingExecutableDoesNotReadAssetsOrCreateRuntimeDirectory() {
        val root = File(files.root, "runtime")
        val runtime = PackagedPythonRuntime(files.root, root) { error("Unexpected asset read") }
        assertNull(runtime.open(emptyList()))
        assertFalse(root.exists())
    }

    @Test fun missingDigestDoesNotReadArchive() {
        files.newFile("libpython3.so").setExecutable(true)
        val runtime = PackagedPythonRuntime(files.root, File(files.root, "runtime")) { name ->
            check(name == "bootstrap-arm64-v8a.zip.sha256")
            throw FileNotFoundException(name)
        }
        assertNull(runtime.open(emptyList()))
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
