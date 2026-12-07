package com.example.qqaihelper.python

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Installs only bundled runtime data. Native libraries remain in the APK install directory. */
internal class BootstrapInstaller(private val root: File) {
    @Throws(IOException::class)
    fun install(expectedSha256: String, openAsset: () -> InputStream): File = synchronized(installLock) {
        require(shaPattern.matches(expectedSha256)) { "Expected a lowercase SHA-256 digest" }
        val parent = Files.createDirectories(root.toPath())
        val installed = parent.resolve(expectedSha256)
        if (Files.isDirectory(installed, NOFOLLOW_LINKS)) return@synchronized installed.toFile()
        if (Files.exists(installed, NOFOLLOW_LINKS)) throw IOException("Bootstrap destination is not a directory")

        val staging = Files.createTempDirectory(parent, ".bootstrap-")
        try {
            val archive = staging.resolve("data.zip")
            val digest = MessageDigest.getInstance("SHA-256")
            openAsset().use { input ->
                DigestOutputStream(Files.newOutputStream(archive, CREATE_NEW, java.nio.file.StandardOpenOption.WRITE), digest)
                    .use { output -> input.copyBounded(output, MAX_ARCHIVE_BYTES) }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            if (actual != expectedSha256) throw IOException("Bootstrap checksum mismatch")

            val data = Files.createDirectory(staging.resolve("data"))
            ZipFile(archive.toFile()).use { zip ->
                if (zip.size() > MAX_ENTRIES) throw IOException("Too many bootstrap entries")
                var remaining = MAX_DATA_BYTES
                var hasLibrary = false
                val seen = HashSet<String>()
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val name = entry.name.removeSuffix("/")
                    if (!seen.add(name) || name.split('/').any { it.isEmpty() || it == "." || it == ".." } ||
                        name.any { it == '\\' || it.isISOControl() } ||
                        !(name == "MANIFEST.sha256" && !entry.isDirectory ||
                            name.startsWith("lib/python3/") ||
                            entry.isDirectory && (name == "lib" || name == "lib/python3"))) {
                        throw IOException("Unsupported bootstrap entry")
                    }
                    val target = data.resolve(name)
                    if (entry.isDirectory) {
                        Files.createDirectories(target)
                    } else {
                        Files.createDirectories(target.parent)
                        var written = 0L
                        zip.getInputStream(entry).buffered().use { input ->
                            input.mark(4)
                            val prefix = ByteArray(4)
                            var count = 0
                            while (count < prefix.size) {
                                val read = input.read(prefix, count, prefix.size - count)
                                if (read < 0) break
                                count += read
                            }
                            if (prefix.contentEquals(ELF_MAGIC)) throw IOException("Native bootstrap entry")
                            input.reset()
                            Files.newOutputStream(target, CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)
                                .use { output -> written = input.copyBounded(output, remaining) }
                        }
                        remaining -= written
                        hasLibrary = hasLibrary || name == STANDARD_LIBRARY
                    }
                }
                if (!hasLibrary || "MANIFEST.sha256" !in seen) throw IOException("Incomplete bootstrap package")
            }
            Files.move(data, installed, ATOMIC_MOVE)
            installed.toFile()
        } finally {
            staging.toFile().deleteRecursively()
        }
    }

    private fun InputStream.copyBounded(output: OutputStream, limit: Long): Long {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val count = read(buffer)
            if (count < 0) return total
            total += count
            if (total > limit) throw IOException("Bootstrap exceeds size limit")
            output.write(buffer, 0, count)
        }
    }

    private companion object {
        val installLock = Any()
        val shaPattern = Regex("[0-9a-f]{64}")
        const val STANDARD_LIBRARY = "lib/python3/python314.zip"
        val ELF_MAGIC = byteArrayOf(0x7f, 0x45, 0x4c, 0x46)
        const val MAX_ARCHIVE_BYTES = 128L * 1024 * 1024
        const val MAX_DATA_BYTES = 256L * 1024 * 1024
        const val MAX_ENTRIES = 30_000
    }
}
