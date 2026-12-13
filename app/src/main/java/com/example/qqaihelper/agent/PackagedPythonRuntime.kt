package com.example.qqaihelper.agent

import com.example.qqaihelper.python.BootstrapInstaller
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/** Opens only the native interpreter and data distributed together in the APK. */
internal class PackagedPythonRuntime(
    private val nativeDirectory: File,
    private val dataDirectory: File,
    private val openAsset: (String) -> InputStream
) {
    fun open(
        scripts: Collection<File>,
        largeReadScripts: Collection<File> = emptyList(),
        processStartGuard: ((() -> Process) -> Process)? = null,
    ): TermuxPythonRunner? {
        val executable = File(nativeDirectory, "libpython3.so")
        val checksum = try {
            openAsset("$ARCHIVE.sha256")
        } catch (cause: FileNotFoundException) {
            if (!executable.exists()) return null
            throw IOException("Missing packaged Python checksum record", cause)
        }
        val digest = checksum.buffered().use { input ->
            if (!executable.isFile || !executable.canExecute()) {
                throw IOException("Missing or unusable packaged Python executable")
            }
            val record = buildString {
                repeat(MAX_CHECKSUM_BYTES + 1) {
                    val value = input.read()
                    if (value == -1) return@buildString
                    append(value.toChar())
                }
            }
            CHECKSUM.matchEntire(record)?.groupValues?.get(1)
                ?: throw IOException("Invalid packaged Python checksum record")
        }
        val home = BootstrapInstaller(dataDirectory).install(digest) { openAsset(ARCHIVE) }
        val library = File(home, "lib/python3/python314.zip")
        if (!library.isFile) throw IOException("Missing packaged Python standard library")
        return TermuxPythonRunner(executable, home, library, scripts, largeReadScripts, processStartGuard)
    }

    private companion object {
        const val ARCHIVE = "bootstrap-arm64-v8a.zip"
        const val MAX_CHECKSUM_BYTES = 64 + 2 + ARCHIVE.length + 1
        val CHECKSUM = Regex("([0-9a-f]{64}) [ *]${Regex.escape(ARCHIVE)}\n?")
    }
}
