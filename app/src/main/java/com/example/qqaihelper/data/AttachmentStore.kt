package com.example.qqaihelper.data

import android.content.Context
import android.net.Uri
import android.graphics.BitmapFactory
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/** App-private attachment files with stable IDs and bounded imports. */
class AttachmentStore(context: Context) {
    private val appContext = context.applicationContext
    private val root = File(appContext.filesDir, "attachments").apply { mkdirs() }

    data class Attachment(
        val id: String,
        val name: String,
        val mimeType: String,
        val size: Long,
        val sha256: String,
        val file: File
    )

    fun importUri(uri: Uri, maxBytes: Long = MAX_BYTES, appLimitBytes: Long = StorageUsage.HARD_LIMIT_BYTES): Attachment =
        StorageUsage.withBudgetLock { importLocked(uri, maxBytes, appLimitBytes) }

    private fun importLocked(uri: Uri, maxBytes: Long, appLimitBytes: Long): Attachment {
        require(uri.scheme == "content" && !uri.authority.isNullOrBlank()) { "仅可导入通过系统分享或文件选择器授权的文件。" }
        require(maxBytes in 1..MAX_BYTES && appLimitBytes > 0) { LIMIT_MESSAGE }
        val beforeImport = StorageUsage.enforceCacheLimit(appContext, appLimitBytes)
        val availableAppBytes = appLimitBytes - beforeImport.appBytes
        require(availableAppBytes > 0) { "应用占用已达到 300 MB 上限，无法添加附件。请清理缓存或移除其他扩展文件。" }
        val importLimit = minOf(maxBytes, availableAppBytes)
        val resolver = appContext.contentResolver
        val rawName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null).use { cursor ->
            val index = cursor?.getColumnIndex(OpenableColumns.DISPLAY_NAME) ?: -1
            if (index >= 0 && cursor?.moveToFirst() == true) cursor.getString(index) else "attachment"
        }
        val name = rawName.orEmpty().substringAfterLast('/').substringAfterLast('\\')
            .filterNot(Char::isISOControl).take(160).ifBlank { "attachment" }
        val mime = resolver.getType(uri)?.substringBefore(';')?.trim()?.lowercase()
            ?.takeIf { MIME.matches(it) } ?: "application/octet-stream"
        val id = UUID.randomUUID().toString()
        val file = File(root, id)
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        try {
            resolver.openInputStream(uri)?.use { input -> file.outputStream().use { output ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    size += read
                    require(size <= importLimit) {
                        if (availableAppBytes < maxBytes) "剩余应用空间不足以保存此附件，请清理缓存或选择更小的文件。" else LIMIT_MESSAGE
                    }
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                }
            } } ?: throw IllegalArgumentException("无法读取附件")
            require(size > 0) { "文件为空，请重新选择。" }
            if (mime.startsWith("image/")) validateImage(file, mime)
        } catch (failure: Exception) {
            file.delete()
            throw failure
        }
        return Attachment(id, name, mime, size, digest.digest().toHex(), file)
    }

    // Validate a bounded preview, never transcode or OCR the bytes sent to the model.
    private fun validateImage(file: File, mime: String) {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        val error = "图片损坏、格式不匹配或当前设备无法读取，请重新选择。"
        require(options.outWidth > 0 && options.outHeight > 0 &&
            options.outMimeType == mime && options.outWidth.toLong() * options.outHeight <= 100_000_000) { error }
        options.inJustDecodeBounds = false
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 512) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        val preview = BitmapFactory.decodeFile(file.path, options) ?: throw IllegalArgumentException(error)
        preview.recycle()
    }

    /** Reads a previously imported, app-owned attachment and verifies its stored digest. */
    fun read(id: String, expectedSize: Long, expectedSha256: String): ByteArray {
        require(UUID_PATTERN.matches(id)) { "附件引用无效" }
        require(expectedSize in 0..MAX_BYTES) { "附件超出当前读取上限" }
        val file = File(root, id)
        if (!file.isFile || file.canonicalFile.parentFile != root.canonicalFile || file.length() != expectedSize) {
            throw IOException("附件文件不可用")
        }
        val bytes = file.readBytes()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()
        if (!digest.equals(expectedSha256, ignoreCase = true)) throw IOException("附件完整性校验失败")
        return bytes
    }

    fun delete(id: String): Boolean = UUID_PATTERN.matches(id) && File(root, id).delete()

    fun clearOrphans(referencedIds: Set<String>) {
        root.listFiles().orEmpty().filter { it.name !in referencedIds }.forEach { it.delete() }
    }

    companion object {
        const val MAX_COUNT = 8
        const val LIMIT_MESSAGE = "每条消息最多 8 个附件，合计不能超过 8 MiB。"
        private val MIME = Regex("[a-z0-9.+_-]+/[a-z0-9.+_-]+")
        const val MAX_BYTES = 8L * 1024L * 1024L
        private val UUID_PATTERN = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}

