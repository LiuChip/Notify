package com.example.qqaihelper.input

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import com.example.qqaihelper.data.StorageUsage

/** Imports one pinned upstream model into app-private storage and revalidates before use. */
internal class WhisperModelStore(
    private val privateDirectory: File,
    private val spec: Spec = BASE_MODEL,
    private val appUsageBytes: () -> Long = { 0L },
    private val appLimitBytes: Long = StorageUsage.HARD_LIMIT_BYTES,
) {
    data class Spec(val fileName: String, val sha256: String, val maxBytes: Long) {
        init {
            require(fileName == File(fileName).name && fileName.isNotBlank())
            require(sha256.matches(Regex("[0-9a-f]{64}")))
            require(maxBytes in 1..MAX_ALLOWED_MODEL_BYTES)
        }
    }

    @Synchronized
    fun importModel(input: InputStream): File = StorageUsage.withBudgetLock {
        require(appLimitBytes > 0)
        require(privateDirectory.exists() || privateDirectory.mkdirs()) { "Unable to create private model storage" }
        require(privateDirectory.isDirectory && !Files.isSymbolicLink(privateDirectory.toPath())) {
            "Invalid private model storage"
        }
        val root = privateDirectory.canonicalFile
        val target = File(root, spec.fileName)
        require(target.parentFile == root && !Files.isSymbolicLink(target.toPath())) { "Invalid model destination" }
        val availableAppBytes = (appLimitBytes - appUsageBytes()).coerceAtLeast(0)
        val temporary = File(root, "${spec.fileName}.part")
        require(!Files.isSymbolicLink(temporary.toPath())) { "Invalid temporary model destination" }
        temporary.delete()
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            input.use { source ->
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= spec.maxBytes) { "Whisper model exceeds size limit" }
                        require(total <= availableAppBytes) { "模型文件会超过应用 300 MB 存储上限，请清理缓存或移除其他文件。" }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
            require(total > 0) { "Whisper model is empty" }
            require(digest.digest().toHex() == spec.sha256) { "Whisper model checksum mismatch" }
            Files.move(
                temporary.toPath(), target.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING
            )
            require(verifiedModel() != null) { "Whisper model verification failed" }
            target
        } catch (failure: Exception) {
            temporary.delete()
            throw failure
        }
    }

    @Synchronized
    fun verifiedModel(): File? {
        val root = runCatching { privateDirectory.canonicalFile }.getOrNull() ?: return null
        if (!root.isDirectory || Files.isSymbolicLink(root.toPath())) return null
        val model = File(root, spec.fileName)
        if (model.parentFile != root || Files.isSymbolicLink(model.toPath()) || !model.isFile) return null
        if (model.length() !in 1..spec.maxBytes) {
            model.delete()
            return null
        }
        val digest = MessageDigest.getInstance("SHA-256")
        return try {
            FileInputStream(model).use { input ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            if (digest.digest().toHex() == spec.sha256) model else {
                model.delete()
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    companion object {
        private const val COPY_BUFFER_BYTES = 64 * 1024
        private const val MAX_ALLOWED_MODEL_BYTES = 256L * 1024 * 1024
        // ggml-org/whisper.cpp models/README.md, pinned base model checksum.
        val BASE_MODEL = Spec(
            "ggml-base.bin",
            "60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe",
            200L * 1024 * 1024
        )
    }
}
