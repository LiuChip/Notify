package com.example.qqaihelper.input

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.graphics.scale
import com.example.qqaihelper.input.ImagePayloadPreparationException.Reason
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32

internal data class PreparedImagePayload(val mimeType: String, val bytes: ByteArray)

internal class ImagePayloadPreparationException(val reason: Reason) : IOException(reason.name) {
    enum class Reason {
        UNSUPPORTED_PLATFORM, READ_FAILED, INVALID_IMAGE, UNSUPPORTED_FORMAT, INPUT_TOO_LARGE,
        DIMENSIONS_TOO_LARGE, OUTPUT_TOO_LARGE, ENCODE_FAILED
    }
}

/** Blocking, local-only normalization. Call off the main thread; the caller owns the stream. */
internal class ImagePayloadPreparer {
    fun prepare(input: InputStream): PreparedImagePayload {
        // Pre-P BitmapFactory can return partial pixels without reporting decode failure.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) fail(Reason.UNSUPPORTED_PLATFORM)
        val (decoded, format) = readAndDecode(input)
        return try {
            checkDimensions(decoded.width, decoded.height)
            // Small panoramic screenshots often have 8–12 px glyphs. Preserve the entire row
            // (including distant time/room columns) and bound the scaled image to 2048 × 512.
            if (format == Format.PNG && decoded.width in 480..1024 && decoded.height in 64..256 &&
                decoded.width >= 3 * decoded.height) {
                val scaled = decoded.scale(decoded.width * 2, decoded.height * 2)
                try { encode(scaled, format) } finally { scaled.recycle() }
            } else encode(decoded, format)
        } finally {
            decoded.recycle()
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun readAndDecode(input: InputStream): Pair<Bitmap, Format> {
        val encoded = readBounded(input)
        val format = inspectContainer(encoded.bytes, encoded.size)
        val decoded = try {
            decodeStrict(encoded, format)
        } catch (error: ImagePayloadPreparationException) {
            throw error
        } catch (_: IOException) {
            fail(Reason.INVALID_IMAGE)
        } catch (_: IllegalArgumentException) {
            fail(Reason.INVALID_IMAGE)
        }
        return decoded to format
    }

    private fun readBounded(input: InputStream): BoundedBuffer {
        val encoded = BoundedBuffer()
        val buffer = ByteArray(READ_CHUNK_BYTES)
        try {
            while (encoded.size < MAX_BYTES) {
                val count = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES - encoded.size))
                if (count < 0) return encoded
                if (count == 0) {
                    val single = input.read()
                    if (single < 0) return encoded
                    encoded.write(single)
                } else {
                    encoded.write(buffer, 0, count)
                }
                if (encoded.overflowed) fail(Reason.INPUT_TOO_LARGE)
            }
            if (input.read() != -1) fail(Reason.INPUT_TOO_LARGE)
        } catch (error: ImagePayloadPreparationException) {
            throw error
        } catch (_: IOException) {
            fail(Reason.READ_FAILED)
        }
        return encoded
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun decodeStrict(encoded: BoundedBuffer, format: Format): Bitmap {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(encoded.bytes, 0, encoded.size))
        // ImageDecoder bakes EXIF orientation into the decoded pixels before re-encoding.
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            checkHeader(format, info.mimeType, info.size.width, info.size.height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            decoder.setOnPartialImageListener { false }
        }
    }

    private fun checkHeader(expected: Format, actualMime: String?, width: Int, height: Int) {
        if (actualMime != expected.mimeType) fail(Reason.INVALID_IMAGE)
        checkDimensions(width, height)
    }

    private fun checkDimensions(width: Int, height: Int) {
        if (width <= 0 || height <= 0) fail(Reason.INVALID_IMAGE)
        if (width > MAX_EDGE || height > MAX_EDGE || width.toLong() * height > MAX_PIXELS) {
            fail(Reason.DIMENSIONS_TOO_LARGE)
        }
    }

    private fun encode(bitmap: Bitmap, inputFormat: Format): PreparedImagePayload {
        // Lossless PNG for PNG/WebP avoids a second lossy encode and keeps transparency.
        val isJpeg = inputFormat == Format.JPEG
        val compression = if (isJpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
        val output = BoundedBuffer()
        val compressed = bitmap.compress(compression, 90, output)
        // Do not throw from a native write callback. Discard overflow and fail here.
        if (output.overflowed) fail(Reason.OUTPUT_TOO_LARGE)
        if (!compressed || output.size == 0) fail(Reason.ENCODE_FAILED)
        val mimeType = if (isJpeg) Format.JPEG.mimeType else Format.PNG.mimeType
        return PreparedImagePayload(mimeType, output.bytes.copyOf(output.size))
    }

    private fun inspectContainer(bytes: ByteArray, size: Int): Format = when {
        size == 0 -> fail(Reason.INVALID_IMAGE)
        size >= 2 && bytes.u8(0) == 0xff && bytes.u8(1) == 0xd8 -> {
            if (size < 4 || bytes.u8(size - 2) != 0xff || bytes.u8(size - 1) != 0xd9) {
                fail(Reason.INVALID_IMAGE)
            }
            Format.JPEG
        }
        size >= PNG_SIGNATURE.size && PNG_SIGNATURE.indices.all { bytes.u8(it) == PNG_SIGNATURE[it] } -> {
            checkPngChunks(bytes, size)
            Format.PNG
        }
        size >= 12 && bytes.matchesAscii(0, "RIFF") && bytes.matchesAscii(8, "WEBP") -> {
            checkWebpChunks(bytes, size)
            Format.WEBP
        }
        else -> fail(Reason.UNSUPPORTED_FORMAT)
    }

    private fun checkPngChunks(bytes: ByteArray, size: Int) {
        var offset = PNG_SIGNATURE.size
        val crc = CRC32()
        while (size - offset >= 12) {
            val length = bytes.u32be(offset)
            if (length > size - offset - 12) fail(Reason.INVALID_IMAGE)
            val dataLength = length.toInt()
            val typeOffset = offset + 4
            val crcOffset = typeOffset + 4 + dataLength
            crc.reset()
            crc.update(bytes, typeOffset, 4 + dataLength)
            if (crc.value != bytes.u32be(crcOffset)) fail(Reason.INVALID_IMAGE)
            offset = crcOffset + 4
            if (bytes.matchesAscii(typeOffset, "IEND")) {
                if (dataLength != 0 || offset != size) fail(Reason.INVALID_IMAGE)
                return
            }
        }
        fail(Reason.INVALID_IMAGE)
    }

    private fun checkWebpChunks(bytes: ByteArray, size: Int) {
        if (bytes.u32le(4) + 8 != size.toLong()) fail(Reason.INVALID_IMAGE)
        var offset = 12
        while (size - offset >= 8) {
            val length = bytes.u32le(offset + 4)
            val paddedLength = length + (length and 1L)
            if (paddedLength > size - offset - 8) fail(Reason.INVALID_IMAGE)
            offset += 8 + paddedLength.toInt()
        }
        if (offset != size) fail(Reason.INVALID_IMAGE)
    }

    private class BoundedBuffer : OutputStream() {
        var bytes = ByteArray(READ_CHUNK_BYTES)
            private set
        var size = 0
            private set
        var overflowed = false
            private set

        override fun write(value: Int) {
            if (!reserve(1)) return
            bytes[size++] = value.toByte()
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            if (!reserve(length)) return
            buffer.copyInto(bytes, size, offset, offset + length)
            size += length
        }

        private fun reserve(length: Int): Boolean {
            if (overflowed || length > MAX_BYTES - size) {
                overflowed = true
                return false
            }
            val needed = size + length
            if (needed > bytes.size) bytes = bytes.copyOf(maxOf(needed, bytes.size * 2).coerceAtMost(MAX_BYTES))
            return true
        }
    }

    private enum class Format(val mimeType: String) {
        JPEG("image/jpeg"), PNG("image/png"), WEBP("image/webp")
    }

    companion object {
        fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

        private const val READ_CHUNK_BYTES = 16 * 1024
        private const val MAX_BYTES = 8 * 1024 * 1024
        private const val MAX_EDGE = 8192
        private const val MAX_PIXELS = 16_000_000L
        private val PNG_SIGNATURE = intArrayOf(137, 80, 78, 71, 13, 10, 26, 10)

        private fun ByteArray.u8(offset: Int): Int = this[offset].toInt() and 0xff

        private fun ByteArray.u32be(offset: Int): Long =
            (u8(offset).toLong() shl 24) or (u8(offset + 1).toLong() shl 16) or
                (u8(offset + 2).toLong() shl 8) or u8(offset + 3).toLong()

        private fun ByteArray.u32le(offset: Int): Long =
            u8(offset).toLong() or (u8(offset + 1).toLong() shl 8) or
                (u8(offset + 2).toLong() shl 16) or (u8(offset + 3).toLong() shl 24)

        private fun ByteArray.matchesAscii(offset: Int, text: String): Boolean =
            text.indices.all { u8(offset + it) == text[it].code }

        private fun fail(reason: Reason): Nothing = throw ImagePayloadPreparationException(reason)
    }
}
