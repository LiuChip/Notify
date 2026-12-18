package com.example.qqaihelper.agent

import com.example.qqaihelper.python.BootstrapInstaller
import com.example.qqaihelper.python.PythonDependencyInstaller
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/** Opens only the native interpreter and data distributed together in the APK. */
internal class PackagedPythonRuntime(
    private val nativeDirectory: File?,
    private val dataDirectory: File,
    private val openAsset: (String) -> InputStream,
) {
    internal var documentDependenciesSha256: String = DOCUMENT_DEPENDENCIES_SHA256
    fun open(
        scripts: Collection<File>,
        largeReadScripts: Collection<File> = emptyList(),
        reviewedPackages: File? = null,
        processStartGuard: ((() -> Process) -> Process)? = null,
    ): TermuxPythonRunner? {
        val executable = File(nativeDirectory ?: return null, "libpython3.so")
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
        val dependencies = PythonDependencyInstaller(File(dataDirectory, "document-python-packages"))
            .install(documentDependenciesSha256) { openAsset(DOCUMENT_DEPENDENCIES_ARCHIVE) }
        return TermuxPythonRunner(executable, home, library, scripts, largeReadScripts, processStartGuard, dependencies, reviewedPackages)
    }

    private companion object {
        const val ARCHIVE = "bootstrap-arm64-v8a.zip"
        const val DOCUMENT_DEPENDENCIES_ARCHIVE = "python-dependencies.zip"
        const val DOCUMENT_DEPENDENCIES_SHA256 = "14c5f099560e305f7e411e973f932ccf4499c515b728f53d8751f958c8d90c3b"
        const val MAX_CHECKSUM_BYTES = 64 + 2 + ARCHIVE.length + 1
        val CHECKSUM = Regex("([0-9a-f]{64}) [ *]${Regex.escape(ARCHIVE)}\n?")
    }
}
