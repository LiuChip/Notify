package com.example.qqaihelper.agent

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.util.UUID

/** Flat, session-specific copies only. Never resolve a model-supplied path or content URI. */
internal class ChatWorkspace(context: Context, session: String) {
    private val root = File(context.noBackupFilesDir, "chat-workspaces")
    private val folder = File(root, UUID.fromString(session).toString())

    fun directory(): File {
        require(!Files.isSymbolicLink(root.toPath()) && !Files.isSymbolicLink(folder.toPath()))
        check(folder.mkdirs() || folder.isDirectory)
        return folder
    }

    fun file(name: String): File {
        require(valid(name))
        val target = File(directory(), name)
        require(!Files.exists(target.toPath(), NOFOLLOW_LINKS) || Files.isRegularFile(target.toPath(), NOFOLLOW_LINKS))
        return target
    }

    fun files(): List<File> = directory().listFiles().orEmpty().filter {
        valid(it.name) && Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS)
    }.sortedBy { it.name }

    fun open(name: String): InputStream = Files.newInputStream(file(name).toPath(), READ, NOFOLLOW_LINKS)

    fun text(name: String, limit: Int = 8192): String {
        val bytes = open(name).use { it.bounded(limit) }
        return bytes.decodeToString(throwOnInvalidSequence = true).also { require('\u0000' !in it) }
    }

    fun save(name: String, stream: InputStream, replace: Boolean = false) {
        val data = stream.bounded(MAX_FILE)
        synchronized(lock) {
            val target = file(name)
            require(replace || !target.exists())
            val others = files().filterNot { it == target }
            require(others.size < 32 && others.sumOf { it.length() } + data.size <= 16L * 1024 * 1024)
            val staging = File.createTempFile(".copy", null, directory())
            try {
                staging.writeBytes(data)
                Files.move(staging.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } finally { staging.delete() }
        }
    }

    fun clear() = synchronized(lock) {
        if (Files.isDirectory(root.toPath(), NOFOLLOW_LINKS) && Files.isDirectory(folder.toPath(), NOFOLLOW_LINKS)) {
            folder.listFiles().orEmpty().forEach { Files.deleteIfExists(it.toPath()) }
            folder.delete()
        }
    }

    private fun InputStream.bounded(max: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = read(buffer)
            if (n < 0) return output.toByteArray()
            require(output.size() + n <= max)
            output.write(buffer, 0, n)
        }
    }

    private companion object {
        const val MAX_FILE = 8 * 1024 * 1024
        val lock = Any()
        fun valid(name: String) = name.length in 1..96 && name.toByteArray().size <= 240 &&
            name.first() !in ".- " && name == name.trim() && name.none {
                it == '/' || it == '\\' || it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()
            }
    }
}
