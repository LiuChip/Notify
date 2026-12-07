package com.example.qqaihelper.input

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GalleryImageSnapshotTest {
    @get:Rule val folder = TemporaryFolder()

    private val cap = 8 * 1024 * 1024

    @Test fun `preserves exact bytes after the source changes without reopening it`() {
        var opens = 0
        val source = byteArrayOf(1, 2, 3)
        val stream = CountedStream(source)
        val file = snapshotGalleryImage(folder.root, openSource = { opens++; stream })
        source.fill(7)
        assertArrayEquals(byteArrayOf(1, 2, 3), file.readBytes())
        assertEquals(1, opens)
        assertEquals(1, stream.closes)
        assertEquals(folder.root, file.parentFile)
    }

    @Test fun `accepts exactly eight MiB and makes separate files for each selection`() {
        val stream = CountedStream(ByteArray(cap))
        val first = snapshotGalleryImage(folder.root, openSource = { stream })
        val second = snapshotGalleryImage(folder.root, openSource = { CountedStream(byteArrayOf(1)) })
        assertEquals(cap.toLong(), first.length())
        assertEquals(cap, stream.bytesRead)
        assertEquals(1, stream.closes)
        assertTrue(first != second)
        assertEquals(1L, second.length())
    }

    @Test fun `reads only one extra byte and removes the oversized partial file`() {
        val stream = CountedStream(ByteArray(cap + 2))
        assertThrows(IOException::class.java) { snapshotGalleryImage(folder.root, openSource = { stream }) }
        assertEquals(cap + 1, stream.bytesRead)
        assertEquals(1, stream.closes)
        assertEmpty()
    }

    @Test fun `rejects empty or missing provider stream`() {
        val stream = CountedStream(byteArrayOf())
        assertThrows(IOException::class.java) { snapshotGalleryImage(folder.root, openSource = { stream }) }
        assertThrows(IOException::class.java) { snapshotGalleryImage(folder.root, openSource = { null }) }
        assertEquals(1, stream.closes)
        assertEmpty()
    }

    @Test fun `cancellation before opening and after a read leaves no snapshot`() {
        var opens = 0
        assertThrows(CancellationException::class.java) {
            snapshotGalleryImage(folder.root, checkActive = { throw CancellationException() }, openSource = { opens++; null })
        }
        assertEquals(0, opens)
        val stream = CountedStream(ByteArray(128 * 1024))
        assertThrows(CancellationException::class.java) {
            snapshotGalleryImage(folder.root, checkActive = {
                if (stream.bytesRead > 0) throw CancellationException()
            }, openSource = { stream })
        }
        assertTrue(stream.bytesRead in 1 until 128 * 1024)
        assertEquals(1, stream.closes)
        assertEmpty()
    }

    @Test fun `cancellation during source close does not publish an already copied file`() {
        val stream = CountedStream(byteArrayOf(1))
        assertThrows(CancellationException::class.java) {
            snapshotGalleryImage(folder.root, checkActive = {
                if (stream.closes > 0) throw CancellationException()
            }, openSource = { stream })
        }
        assertEquals(1, stream.closes)
        assertEmpty()
    }

    @Test fun `read and close failures each remove the partial file and close once`() {
        for (stream in listOf(
            CountedStream(byteArrayOf(1), failRead = true),
            CountedStream(byteArrayOf(1), failClose = true),
        )) {
            assertThrows(IOException::class.java) { snapshotGalleryImage(folder.root, openSource = { stream }) }
            assertEquals(1, stream.bytesRead)
            assertEquals(1, stream.closes)
            assertEmpty()
        }
    }

    private fun assertEmpty() = assertEquals(emptyList<File>(), folder.root.listFiles()!!.toList())

    private class CountedStream(
        bytes: ByteArray,
        private val failRead: Boolean = false,
        private val failClose: Boolean = false,
    ) : InputStream() {
        private val source = ByteArrayInputStream(bytes)
        var closes = 0
            private set
        var bytesRead = 0
            private set

        override fun read(): Int = source.read().also { if (it >= 0) bytesRead++ }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (failRead && bytesRead > 0) throw IOException("provider read failed")
            return source.read(b, off, len).also { if (it > 0) bytesRead += it }
        }

        override fun close() {
            closes++
            if (failClose) throw IOException("provider close failed")
        }
    }
}
