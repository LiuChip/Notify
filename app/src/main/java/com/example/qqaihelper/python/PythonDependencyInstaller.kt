package com.example.qqaihelper.python

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Installs hash-pinned pure-Python modules without invoking pip or executing archive content. */
internal class PythonDependencyInstaller(private val root: File) {
    @Throws(IOException::class)
    fun install(expectedSha256: String, openAsset: () -> InputStream): File = synchronized(lock) {
        require(hashPattern.matches(expectedSha256)) { "Expected a lowercase SHA-256 digest" }
        Files.createDirectories(root.toPath())
        val destination = root.toPath().resolve(expectedSha256)
        if (Files.isDirectory(destination, NOFOLLOW_LINKS)) return@synchronized destination.toFile()
        if (Files.exists(destination, NOFOLLOW_LINKS)) throw IOException("Dependency destination is not a directory")

        val staging = Files.createTempDirectory(root.toPath(), ".python-deps-")
        try {
            val archive = staging.resolve("dependencies.zip")
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(openAsset(), digest).use { input ->
                Files.newOutputStream(archive, CREATE_NEW).use { output -> input.copyBounded(output, MAX_ARCHIVE_BYTES) }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            if (actual != expectedSha256) throw IOException("Python dependency checksum mismatch")
            val extracted = Files.createDirectory(staging.resolve("site-packages"))
            var remaining = MAX_EXTRACTED_BYTES
            val seen = HashSet<String>()
            var packageFiles = 0
            ZipFile(archive.toFile()).use { zip ->
                if (zip.size() > MAX_ENTRIES) throw IOException("Too many Python dependency entries")
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val name = entry.name.removeSuffix("/")
                    if (!seen.add(name) || name.split('/').any { it.isEmpty() || it == "." || it == ".." } ||
                        name.startsWith("/") || name.any { it == '\\' || it.isISOControl() }) {
                        throw IOException("Unsupported Python dependency entry")
                    }
                    val target = extracted.resolve(name).normalize()
                    if (!target.startsWith(extracted) || target == extracted) throw IOException("Dependency path escapes root")
                    if (entry.isDirectory) Files.createDirectories(target)
                    else {
                        if (!allowedFile(name)) throw IOException("Unsupported Python dependency file")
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
                            if (prefix.contentEquals(ELF_MAGIC)) throw IOException("Native dependency is not allowed")
                            input.reset()
                            Files.newOutputStream(target, CREATE_NEW).use { output ->
                                written = input.copyBounded(output, remaining)
                            }
                        }
                        remaining -= written
                        packageFiles++
                    }
                }
            }
            if (packageFiles == 0) throw IOException("Empty Python dependency archive")
            Files.newOutputStream(extracted.resolve(".archive.sha256"), CREATE_NEW).use { marker ->
                marker.write(expectedSha256.toByteArray(Charsets.US_ASCII))
            }
            Files.move(extracted, destination, ATOMIC_MOVE)
            destination.toFile()
        } finally {
            staging.toFile().deleteRecursively()
        }
    }

    private fun allowedFile(name: String): Boolean {
        val leaf = name.substringAfterLast('/')
        if (leaf in DIST_INFO_FILES) return true
        val lower = name.lowercase()
        // Preserve upstream license notices shipped beneath package .dist-info directories.
        if (".dist-info/" in lower && leaf in DIST_INFO_LICENSE_FILES) return true
        return lower.endsWith(".py") || lower.endsWith(".txt") || lower.endsWith(".rst") ||
            lower.endsWith(".md") || lower.endsWith(".json") || lower.endsWith(".toml") ||
            lower.endsWith(".cfg") || lower.endsWith(".typed") || lower.endsWith(".license") ||
            lower.endsWith(".licence") || lower.endsWith(".data") || lower.endsWith(".xml") ||
            lower.endsWith(".html") || lower.endsWith(".css")
    }

    private fun InputStream.copyBounded(output: java.io.OutputStream, limit: Long): Long {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val count = read(buffer)
            if (count < 0) return total
            total += count
            if (total > limit) throw IOException("Python dependency archive exceeds size limit")
            output.write(buffer, 0, count)
        }
    }

    private companion object {
        val lock = Any()
        val hashPattern = Regex("[0-9a-f]{64}")
        val DIST_INFO_FILES = setOf("INSTALLER", "METADATA", "RECORD", "REQUESTED", "WHEEL")
        val DIST_INFO_LICENSE_FILES = setOf("LICENSE", "LICENCE", "LICENCE.python", "COPYING", "NOTICE", "AUTHORS")
        val ELF_MAGIC = byteArrayOf(0x7f, 0x45, 0x4c, 0x46)
        const val MAX_ARCHIVE_BYTES = 16L * 1024 * 1024
        const val MAX_EXTRACTED_BYTES = 48L * 1024 * 1024
        const val MAX_ENTRIES = 12_000
    }
}
