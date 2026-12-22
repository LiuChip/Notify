package com.example.qqaihelper.data

import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * A plain ZIP or a password-protected stream of independently authenticated records.
 * A fresh key per export, monotonically numbered nonces and an authenticated end record
 * bind the order and length. Even providers buffering GCM decrypts only hold one record.
 */
internal object BackupEnvelope {
    private val MAGIC = "NOTIFY01".toByteArray(Charsets.US_ASCII)
    private const val CHUNK = 256 * 1024
    private const val TAG_BYTES = 16
    private const val SALT_BYTES = 16

    private fun key(password: CharArray, salt: ByteArray): SecretKeySpec {
        require(password.size in 1..1024)
        val spec = PBEKeySpec(password, salt, 600_000, 256)
        try {
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return try { SecretKeySpec(bytes, "AES") } finally { bytes.fill(0) }
        } finally {
            spec.clearPassword()
        }
    }

    private fun cipher(mode: Int, key: SecretKeySpec, index: Long): Cipher {
        val nonce = ByteBuffer.allocate(12).putInt(0).putLong(index).array()
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(TAG_BYTES * 8, nonce))
            updateAAD(MAGIC)
        }
    }

    fun write(output: OutputStream, password: CharArray?, block: (OutputStream) -> Unit) {
        if (password == null) return block(output)
        val salt = ByteArray(SALT_BYTES).also(SecureRandom()::nextBytes)
        val key = key(password, salt)
        val target = DataOutputStream(output)
        target.write(MAGIC)
        target.write(salt)
        var index = 0L
        val records = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                var written = 0
                while (written < len) {
                    val count = minOf(CHUNK, len - written)
                    val bytes = cipher(Cipher.ENCRYPT_MODE, key, index++).doFinal(b, off + written, count)
                    target.writeInt(bytes.size)
                    target.write(bytes)
                    written += count
                }
            }
        }
        BufferedOutputStream(records, CHUNK).also { block(it); it.flush() }
        target.writeInt(TAG_BYTES)
        target.write(cipher(Cipher.ENCRYPT_MODE, key, index).doFinal())
        target.flush()
    }

    /** Return the original on-disk size and whether an envelope was present. */
    fun read(input: InputStream, target: OutputStream, password: CharArray?, limit: Long): Pair<Long, Boolean> {
        val source = DataInputStream(input.buffered())
        val prefix = ByteArray(MAGIC.size).also(source::readFully)
        if (!prefix.contentEquals(MAGIC)) {
            target.write(prefix)
            return (prefix.size + source.copyLimited(target, limit - prefix.size)) to false
        }
        if (password == null || password.isEmpty()) throw IOException("Password required")
        val salt = ByteArray(SALT_BYTES).also(source::readFully)
        val key = key(password, salt)
        var total = (MAGIC.size + SALT_BYTES).toLong()
        var index = 0L
        while (true) {
            val size = source.readInt()
            total += 4L + size
            require(size in TAG_BYTES..CHUNK + TAG_BYTES && total <= limit)
            val encrypted = ByteArray(size).also(source::readFully)
            val bytes = cipher(Cipher.DECRYPT_MODE, key, index++).doFinal(encrypted)
            if (bytes.isEmpty()) {
                require(source.read() == -1)
                return total to true
            }
            target.write(bytes)
        }
    }
}

internal fun InputStream.copyLimited(output: OutputStream, limit: Long): Long {
    val buffer = ByteArray(32 * 1024)
    var bytes = 0L
    while (true) {
        val count = read(buffer)
        if (count < 0) return bytes
        bytes += count
        if (bytes > limit) throw IOException("Backup too large")
        output.write(buffer, 0, count)
    }
}
