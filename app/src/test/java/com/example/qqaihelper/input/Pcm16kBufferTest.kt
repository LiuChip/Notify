package com.example.qqaihelper.input

import android.media.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class Pcm16kBufferTest {
    @Test fun preservesMonoAtWhisperRate() {
        val output = Pcm16kBuffer(100)
        output.append(pcm16(0, 16_384, -16_384), 16_000, 1, AudioFormat.ENCODING_PCM_16BIT)
        assertArrayEquals(floatArrayOf(0f, 0.5f, -0.5f), output.toArray(), 0.0001f)
    }

    @Test fun linearlyUpsamplesEightKhzToSixteenKhz() {
        val output = Pcm16kBuffer(100)
        output.append(pcm16(0, 32_767, 0), 8_000, 1, AudioFormat.ENCODING_PCM_16BIT)
        assertArrayEquals(floatArrayOf(0f, 32_767 / 65_536f, 32_767 / 32_768f, 32_767 / 65_536f, 0f), output.toArray(), 0.0001f)
    }

    @Test fun downsamplesFortyEightKhzAndDownmixesStereo() {
        val output = Pcm16kBuffer(100)
        output.append(pcm16(0, 8_000, 16_000, 24_000, 0, -8_000, 8_000, 8_000), 48_000, 2, AudioFormat.ENCODING_PCM_16BIT)
        assertArrayEquals(floatArrayOf(4_000 / 32_768f, 8_000 / 32_768f), output.toArray(), 0.0001f)
    }

    @Test fun supportsFloatPcmAndRejectsUnsupportedOrOversizedInput() {
        val floats = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).apply {
            putFloat(0.25f)
            putFloat(-0.25f)
            flip()
        }
        val output = Pcm16kBuffer(100)
        output.append(floats, 16_000, 1, AudioFormat.ENCODING_PCM_FLOAT)
        assertArrayEquals(floatArrayOf(0.25f, -0.25f), output.toArray(), 0.0001f)

        assertThrows(java.io.IOException::class.java) {
            Pcm16kBuffer(100).append(pcm16(1), 16_000, 1, 999)
        }
        assertThrows(java.io.IOException::class.java) {
            Pcm16kBuffer(1).append(pcm16(1, 2), 16_000, 1, AudioFormat.ENCODING_PCM_16BIT)
        }
    }

    @Test fun enforcesStableInputRateAndNonEmptyOutput() {
        val output = Pcm16kBuffer(100)
        assertThrows(java.io.IOException::class.java) { output.toArray() }
        output.append(pcm16(0), 16_000, 1, AudioFormat.ENCODING_PCM_16BIT)
        assertThrows(IllegalArgumentException::class.java) {
            output.append(pcm16(0), 44_100, 1, AudioFormat.ENCODING_PCM_16BIT)
        }
    }

    private fun pcm16(vararg samples: Int): ByteBuffer =
        ByteBuffer.allocate(samples.size * 2).order(ByteOrder.nativeOrder()).apply {
            samples.forEach { putShort(it.toShort()) }
            flip()
        }
}
