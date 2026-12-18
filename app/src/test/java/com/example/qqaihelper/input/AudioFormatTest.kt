package com.example.qqaihelper.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioFormatTest {
    @Test fun wavRequiresBothRiffAndWaveSignatures() {
        val wav = "RIFF\u0024\u0000\u0000\u0000WAVE".toByteArray()
        assertEquals(AudioFormat.WAV, AudioFormat.detect(wav.inputStream()))
        assertNull(AudioFormat.detect("RIFF\u0024\u0000\u0000\u0000AVI ".byteInputStream()))
    }

    @Test fun m4aRequiresAnAudioBrandAndCompleteFileTypeBox() {
        val m4a = "\u0000\u0000\u0000\u0018ftypM4A \u0000\u0000\u0000\u0000isommp42"
        assertEquals(AudioFormat.M4A, AudioFormat.detect(m4a.byteInputStream()))
        assertNull(AudioFormat.detect(m4a.dropLast(1).byteInputStream()))
        assertNull(AudioFormat.detect(m4a.replace("M4A ", "mp42").byteInputStream()))
    }

    @Test fun rejectsTextAndUnboundedFileTypeBoxes() {
        assertNull(AudioFormat.detect("not audio".byteInputStream()))
        assertNull(AudioFormat.detect("\u007f\u0000\u0000\u0000ftypM4A ".byteInputStream()))
    }

    @Test fun acceptsAudioBrandInCompatibleBrandList() {
        val m4a = "\u0000\u0000\u0000\u0014ftypisom\u0000\u0000\u0000\u0000M4A "
        assertEquals(AudioFormat.M4A, AudioFormat.detect(m4a.byteInputStream()))
    }
}
