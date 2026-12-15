package com.example.qqaihelper.input

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImagePayloadPreparerTest {
    private val preparer = ImagePayloadPreparer()

    @Test fun upscalesSmallDenseScreenshotWithoutCroppingOrChangingAspectRatio() {
        val screenshot = Bitmap.createBitmap(923, 169, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().also { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val payload = preparer.prepare(bytes.toByteArray().inputStream())
        val result = BitmapFactory.decodeByteArray(payload.bytes, 0, payload.bytes.size)
        assertEquals(1846, result.width)
        assertEquals(338, result.height)
    }

    @Test
    @Config(sdk = [26, 27])
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    fun blocksUnsupportedAndroidVersionsBeforeReadingImageStream() {
        val input = FloodInputStream()
        assertFalse(ImagePayloadPreparer.isSupported())
        val error = assertThrows(ImagePayloadPreparationException::class.java) { preparer.prepare(input) }
        assertEquals(ImagePayloadPreparationException.Reason.UNSUPPORTED_PLATFORM, error.reason)
        assertEquals(0, input.bytesRead)
        assertFalse(input.closed)
    }

    @Test
    fun reportsModelImagePreparationAvailableOnSupportedAndroid() {
        assertTrue(ImagePayloadPreparer.isSupported())
    }

    @Test
    fun rejectsUnsupportedImageFormat() {
        // A valid 1x1 GIF is not an allowed input, even if Android can decode it.
        val gif = java.util.Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7")
        assertRejected(ImagePayloadPreparationException.Reason.UNSUPPORTED_FORMAT, gif)
    }

    @Test
    fun rejectsTruncatedJpegEvenWithAValidLeadingHeader() {
        val jpeg = encode(Bitmap.CompressFormat.JPEG)
        assertRejected(ImagePayloadPreparationException.Reason.INVALID_IMAGE, jpeg.copyOf(jpeg.size - 2))
    }

    @Test
    @Config(sdk = [28, 35])
    fun rejectsJpegWithEndMarkerButNoScanData() {
        val jpeg = encode(Bitmap.CompressFormat.JPEG)
        // Stop just before the scan marker: valid frame tables and EOI are not enough.
        val scanStart = jpeg.indices.first { index ->
            index + 1 < jpeg.size && jpeg[index] == 0xff.toByte() && jpeg[index + 1] == 0xda.toByte()
        }
        val damaged = jpeg.copyOf(scanStart) + jpeg.copyOfRange(jpeg.size - 2, jpeg.size)
        assertRejected(ImagePayloadPreparationException.Reason.INVALID_IMAGE, damaged)
    }

    @Test
    fun rejectsPngWithDamagedChunkCrc() {
        val png = encode(Bitmap.CompressFormat.PNG)
        png[29] = (png[29].toInt() xor 1).toByte() // IHDR checksum, not the signature.
        assertRejected(ImagePayloadPreparationException.Reason.INVALID_IMAGE, png)
    }

    @Test
    @Config(sdk = [28, 35])
    fun rejectsPngWithValidContainerButUndecodablePixels() {
        val png = encode(Bitmap.CompressFormat.PNG)
        val damaged = png.copyOfRange(0, 33) +
            pngChunk("IDAT", byteArrayOf(0, 0, 0, 0)) + pngChunk("IEND", byteArrayOf())
        assertRejected(ImagePayloadPreparationException.Reason.INVALID_IMAGE, damaged)
    }

    @Test
    fun rejectsTruncatedWebpWithUnchangedDeclaredSize() {
        val webp = encode(Bitmap.CompressFormat.WEBP_LOSSLESS)
        assertRejected(ImagePayloadPreparationException.Reason.INVALID_IMAGE, webp.copyOf(webp.size - 1))
    }

    @Test
    @Config(sdk = [28, 35])
    fun rejectsWebpWithValidRiffBoundariesButTruncatedPixels() {
        // Lossless 16x16 synthetic RGB grid: (x * 17, y * 17, (x xor y) * 17).
        val webp = java.util.Base64.getDecoder().decode(
            "UklGRooAAABXRUJQVlA4TH0AAAAvD8ADAM1lRP9jF4UveP/DgKBt25jC+cPd/1LoJgIxbFvZNiFchhA+QwgxhBDDR4ghhBhCiOEuQ4Hb" +
                "NorGcJBvVJIcqhH8ik8c3/5q6/r2V1pTWre05tP2qKHeeeBuX97/PLB6i0VvWbnFGrltkdseuZ2R24zcnh938KtBCgA=",
        )
        val clean = preparer.prepare(ByteArrayInputStream(webp))
        assertEquals("image/png", clean.mimeType)
        assertEquals("VP8L", String(webp, 12, 4, Charsets.US_ASCII))
        val container = ByteBuffer.wrap(webp).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val completePayloadSize = container.getInt(16)
        // Preserve the five-byte VP8L image header, but omit most of the compressed pixels.
        val shortPayloadSize = 10
        assertTrue(completePayloadSize > shortPayloadSize)
        val damaged = webp.copyOf(20 + shortPayloadSize)
        ByteBuffer.wrap(damaged).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(4, damaged.size - 8)
            .putInt(16, shortPayloadSize)

        // The decoder must recognize the dimensions, not merely reject the RIFF envelope.
        val header = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(damaged, 0, damaged.size, header)
        assertEquals("image/webp", header.outMimeType)
        assertTrue(header.outWidth > 0 && header.outHeight > 0)
        assertRejected(ImagePayloadPreparationException.Reason.INVALID_IMAGE, damaged)
    }

    @Test
    fun acceptsValidInputAtExactlyEightMiB() {
        val png = encode(Bitmap.CompressFormat.PNG)
        val iendOffset = png.size - 12
        val limit = 8 * 1024 * 1024
        val data = ByteArray(limit - png.size - 12)
        val source = png.copyOfRange(0, iendOffset) + pngChunk("vpAg", data) + png.copyOfRange(iendOffset, png.size)
        assertEquals(limit, source.size)
        val payload = preparer.prepare(ByteArrayInputStream(source))
        assertEquals("image/png", payload.mimeType)
        assertDecoded(payload, alpha = 128)
    }

    @Test
    fun rejectsAfterReadingOnlyOneByteBeyondEightMiB() {
        val input = FloodInputStream()
        val error = assertThrows(ImagePayloadPreparationException::class.java) { preparer.prepare(input) }
        assertEquals(ImagePayloadPreparationException.Reason.INPUT_TOO_LARGE, error.reason)
        assertEquals(8 * 1024 * 1024 + 1, input.bytesRead)
        assertFalse(input.closed)
    }

    @Test
    fun mapsReadFailuresWithoutLeakingSourceDetails() {
        val input = object : InputStream() {
            override fun read(): Int = throw IOException("private source identifier")
        }
        val error = assertThrows(ImagePayloadPreparationException::class.java) { preparer.prepare(input) }
        assertEquals(ImagePayloadPreparationException.Reason.READ_FAILED, error.reason)
        assertEquals("READ_FAILED", error.message)
    }

    @Test
    fun rejectsOversizedEdgeUsingDecoderHeader() {
        val png = withPngDimensions(encode(Bitmap.CompressFormat.PNG), 8193, 1)
        assertRejected(ImagePayloadPreparationException.Reason.DIMENSIONS_TOO_LARGE, png)
    }

    @Test
    fun rejectsOversizedPixelCountBelowEdgeLimit() {
        val png = withPngDimensions(encode(Bitmap.CompressFormat.PNG), 4096, 4096)
        assertRejected(ImagePayloadPreparationException.Reason.DIMENSIONS_TOO_LARGE, png)
    }

    @Test
    fun reencodesPngWithoutOriginalMetadataAndPreservesTransparency() {
        val png = encode(Bitmap.CompressFormat.PNG)
        val metadata = "Comment\u0000private-synthetic-caption".toByteArray()
        val iendOffset = png.size - 12
        val source = png.copyOfRange(0, iendOffset) + pngChunk("tEXt", metadata) + png.copyOfRange(iendOffset, png.size)
        val result = preparer.prepare(ByteArrayInputStream(source))

        assertEquals("image/png", result.mimeType)
        assertFalse(String(result.bytes, Charsets.ISO_8859_1).contains("private-synthetic-caption"))
        assertDecoded(result, alpha = 128)
    }

    @Test
    fun reencodesSyntheticJpegAsJpeg() {
        val result = preparer.prepare(ByteArrayInputStream(encode(Bitmap.CompressFormat.JPEG)))
        assertEquals("image/jpeg", result.mimeType)
        assertDecoded(result, alpha = 255)
    }

    @Test
    @Config(sdk = [28, 35])
    fun appliesExifRotationBeforeRemovingMetadata() {
        assertNormalizedOrientation(orientation = 6, width = 32, height = 64, redX = 16, redY = 16, blueX = 16, blueY = 48)
    }

    @Test
    @Config(sdk = [28, 35])
    fun appliesExifMirrorBeforeRemovingMetadata() {
        assertNormalizedOrientation(orientation = 2, width = 64, height = 32, redX = 48, redY = 16, blueX = 16, blueY = 16)
    }

    @Test
    fun normalizesSyntheticWebpToPngAndPreservesTransparency() {
        val result = preparer.prepare(ByteArrayInputStream(encode(Bitmap.CompressFormat.WEBP_LOSSLESS)))
        assertEquals("image/png", result.mimeType)
        assertDecoded(result, alpha = 128)
    }

    @Test
    fun rejectsIfNormalizedOutputExceedsEightMiB() {
        // Lossy WebP is much smaller than the PNG it expands to for noisy pixels.
        val edge = 2048
        val random = java.util.Random(42)
        val pixels = IntArray(edge * edge) { random.nextInt() or 0xff000000.toInt() }
        val bitmap = Bitmap.createBitmap(pixels, edge, edge, Bitmap.Config.ARGB_8888)
        val webp = try {
            encode(bitmap, Bitmap.CompressFormat.WEBP_LOSSY)
        } finally {
            bitmap.recycle()
        }
        assertTrue(webp.size <= 8 * 1024 * 1024)
        assertRejected(ImagePayloadPreparationException.Reason.OUTPUT_TOO_LARGE, webp)
    }

    private fun assertNormalizedOrientation(
        orientation: Int, width: Int, height: Int, redX: Int, redY: Int, blueX: Int, blueY: Int,
    ) {
        val image = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        val jpeg = try {
            image.eraseColor(Color.BLUE)
            Canvas(image).drawRect(0f, 0f, 32f, 32f, Paint().apply { color = Color.RED })
            encode(image, Bitmap.CompressFormat.JPEG)
        } finally {
            image.recycle()
        }
        val exifSegment = ByteBuffer.allocate(36)
            .putShort(0xffe1.toShort()).putShort(34)
            .put("Exif\u0000\u0000".toByteArray(Charsets.US_ASCII))
            .putShort(0x4d4d).putShort(42).putInt(8) // big-endian TIFF header
            .putShort(1).putShort(0x0112).putShort(3).putInt(1) // one SHORT orientation value
            .putShort(orientation.toShort()).putShort(0).putInt(0)
            .array()
        val source = jpeg.copyOfRange(0, 2) + exifSegment + jpeg.copyOfRange(2, jpeg.size)
        val payload = preparer.prepare(ByteArrayInputStream(source))

        assertFalse(String(payload.bytes, Charsets.ISO_8859_1).contains("Exif\u0000\u0000"))
        val normalized = requireNotNull(BitmapFactory.decodeByteArray(payload.bytes, 0, payload.bytes.size))
        try {
            assertEquals(width, normalized.width)
            assertEquals(height, normalized.height)
            val red = normalized.getPixel(redX, redY)
            val blue = normalized.getPixel(blueX, blueY)
            assertTrue(Color.red(red) > 200 && Color.blue(red) < 50)
            assertTrue(Color.blue(blue) > 200 && Color.red(blue) < 50)
        } finally {
            normalized.recycle()
        }
    }

    private fun assertRejected(reason: ImagePayloadPreparationException.Reason, bytes: ByteArray) {
        val error = assertThrows(ImagePayloadPreparationException::class.java) {
            preparer.prepare(ByteArrayInputStream(bytes))
        }
        assertEquals(reason, error.reason)
    }

    private fun assertDecoded(payload: PreparedImagePayload, alpha: Int) {
        val options = BitmapFactory.Options()
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(payload.bytes, 0, payload.bytes.size, options))
        try {
            assertEquals(payload.mimeType, options.outMimeType)
            assertEquals(4, bitmap.width)
            assertEquals(3, bitmap.height)
            assertEquals(alpha, Color.alpha(bitmap.getPixel(0, 0)))
        } finally {
            bitmap.recycle()
        }
    }

    private fun encode(format: Bitmap.CompressFormat): ByteArray {
        val bitmap = Bitmap.createBitmap(4, 3, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(Color.argb(128, 16, 64, 128))
            encode(bitmap, format)
        } finally {
            bitmap.recycle()
        }
    }

    private fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat): ByteArray =
        ByteArrayOutputStream().apply { assertTrue(bitmap.compress(format, 90, this)) }.toByteArray()

    private fun withPngDimensions(png: ByteArray, width: Int, height: Int): ByteArray {
        val ihdr = png.copyOfRange(16, 29)
        ByteBuffer.wrap(ihdr).putInt(width).putInt(height)
        return png.copyOfRange(0, 8) + pngChunk("IHDR", ihdr) + png.copyOfRange(33, png.size)
    }

    private fun pngChunk(type: String, data: ByteArray): ByteArray {
        val body = type.toByteArray(Charsets.US_ASCII) + data
        val crc = CRC32().apply { update(body) }.value.toInt()
        return ByteBuffer.allocate(12 + data.size).putInt(data.size).put(body).putInt(crc).array()
    }

    private class FloodInputStream : InputStream() {
        var bytesRead = 0
        var closed = false

        override fun read(): Int {
            bytesRead++
            return 0
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            bytesRead += length
            // The read buffer starts zeroed and this stream always returns zero bytes' values.
            return length
        }

        override fun close() { closed = true }
    }
}
