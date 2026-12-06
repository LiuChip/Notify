package com.example.qqaihelper.ui

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.example.qqaihelper.agent.ChangeTransactionStore
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Per-proposal credentials; files are private and deliberately excluded from Android backup. */
internal class OrganizeUndoVault(private val directory: File) {
    fun prepare() { key(create = true) }

    fun save(authorization: ChangeTransactionStore.UndoAuthorization) {
        val id = authorization.transactionId
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, checkNotNull(key(create = false)))
        cipher.updateAAD(id.toByteArray(Charsets.UTF_8))
        val payload = cipher.iv + cipher.doFinal(authorization.token.toByteArray(Charsets.UTF_8))
        check(cipher.iv.size == IV_BYTES)
        check(directory.isDirectory || directory.mkdirs()) { "Could not open organizer undo storage" }
        val target = file(id)
        val stream = target.startWrite()
        try {
            stream.write(payload)
            // AtomicFile.finishWrite only logs a failed sync or rename; do not commit SQLite
            // until the encrypted bytes are confirmed durable and published.
            stream.fd.sync()
            target.finishWrite(stream)
            check(target.readFully().contentEquals(payload)) { "Could not persist organizer undo credential" }
        } catch (failure: Throwable) {
            target.failWrite(stream)
            throw failure
        }
    }

    fun load(id: String): String? {
        val payload = try { file(id).readFully() } catch (_: FileNotFoundException) { return null }
        require(payload.size > IV_BYTES + 16)
        val secret = key(create = false) ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, payload.copyOfRange(0, IV_BYTES)))
        cipher.updateAAD(id.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(payload, IV_BYTES, payload.size - IV_BYTES).toString(Charsets.UTF_8)
    }

    fun remove(id: String) = file(id).delete()

    fun newestFirst(): List<String> = directory.listFiles().orEmpty()
        .filter { it.isFile && canonicalId(it.name) }
        .sortedByDescending(File::lastModified)
        .map(File::getName)

    private fun file(id: String): AtomicFile {
        require(canonicalId(id))
        return AtomicFile(File(directory, id))
    }

    private fun canonicalId(id: String): Boolean = try {
        UUID.fromString(id).toString() == id
    } catch (_: IllegalArgumentException) { false }

    private fun key(create: Boolean): SecretKey? = synchronized(keyLock) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return@synchronized it }
        if (!create) return@synchronized null
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
        }.generateKey()
    }

    private companion object {
        const val ALIAS = "organizer-undo-v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        val keyLock = Any()
    }
}
