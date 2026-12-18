package com.example.qqaihelper.input

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

internal enum class AudioFormat {
    WAV, M4A;

    companion object {
        private const val MAX_FILE_TYPE_BOX_BYTES = 4096

        /** Sniffs the leading signature; it does not validate the audio payload. */
        fun detect(input: InputStream): AudioFormat? {
            val stream = DataInputStream(input)
            val header = ByteArray(12)
            return try {
                stream.readFully(header)
                if (header.tagAt(0) == "RIFF" && header.tagAt(8) == "WAVE") {
                    WAV
                } else if (header.tagAt(4) == "ftyp") {
                    val boxSize = header.take(4).fold(0L) { size, byte ->
                        (size shl 8) or (byte.toLong() and 0xFFL)
                    }
                    if (boxSize !in 16L..MAX_FILE_TYPE_BOX_BYTES.toLong() || boxSize % 4 != 0L) return null
                    val box = header.copyOf(boxSize.toInt())
                    stream.readFully(box, header.size, box.size - header.size)
                    val audioBrand = box.tagAt(8) == "M4A " ||
                        (16 until box.size step 4).any { box.tagAt(it) == "M4A " }
                    if (audioBrand) M4A else null
                } else {
                    null
                }
            } catch (_: EOFException) {
                null
            }
        }

        private fun ByteArray.tagAt(offset: Int): String = String(this, offset, 4, Charsets.US_ASCII)
    }
}
