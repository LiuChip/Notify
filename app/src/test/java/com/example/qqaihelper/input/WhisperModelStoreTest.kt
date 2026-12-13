package com.example.qqaihelper.input

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.Rule

class WhisperModelStoreTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun importsOnlyThePinnedModelAndMakesItAvailablePrivately() {
        val modelBytes = "verified test model".toByteArray()
        val store = store(modelBytes)
        val imported = store.importModel(modelBytes.inputStream())
        assertEquals("ggml-base.bin", imported.name)
        assertArrayEquals(modelBytes, imported.readBytes())
        assertEquals(imported, store.verifiedModel())
    }

    @Test fun rejectsWrongDigestAndDeletesPartialImport() {
        val store = WhisperModelStore(
            File(temporary.root, "models"),
            WhisperModelStore.Spec("ggml-base.bin", "0".repeat(64), 1024)
        )
        assertThrows(IllegalArgumentException::class.java) {
            store.importModel("untrusted model".byteInputStream())
        }
        assertNull(store.verifiedModel())
        assertFalse(File(temporary.root, "models/ggml-base.bin.part").exists())
    }

    @Test fun rejectsOversizedModelBeforePublishing() {
        val store = WhisperModelStore(
            File(temporary.root, "models"),
            WhisperModelStore.Spec("ggml-base.bin", "0".repeat(64), 4)
        )
        assertThrows(IllegalArgumentException::class.java) {
            store.importModel("12345".byteInputStream())
        }
        assertNull(store.verifiedModel())
    }

    @Test fun removesModelThatFailsRevalidation() {
        val modelBytes = "model".toByteArray()
        val store = store(modelBytes)
        val imported = store.importModel(modelBytes.inputStream())
        imported.writeText("tampered")
        assertNull(store.verifiedModel())
        assertFalse(imported.exists())
    }

    private fun store(bytes: ByteArray): WhisperModelStore = WhisperModelStore(
        File(temporary.root, "models"),
        WhisperModelStore.Spec("ggml-base.bin", sha256(bytes), 1024)
    )

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }
}
