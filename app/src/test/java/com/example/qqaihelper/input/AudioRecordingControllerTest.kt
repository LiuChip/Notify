package com.example.qqaihelper.input

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioRecordingControllerTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun deniedPermissionNeverCreatesOrStartsRecorder() {
        var factoryCalls = 0
        val controller = AudioRecordingController(temporary.root, { false }) {
            factoryCalls++
            error("recorder must not be created without permission")
        }
        assertThrows(SecurityException::class.java) { controller.start() }
        assertEquals(0, factoryCalls)
        assertEquals(0, temporary.root.listFiles()?.size ?: 0)
    }

    @Test fun recordsToPrivateM4aAndStopsBeforeReturningFile() {
        var stopped = false
        var released = false
        val controller = AudioRecordingController(temporary.root, { true }) { file ->
            object : AudioRecordingController.Recorder {
                override fun start() { file.writeBytes(byteArrayOf(1, 2, 3)) }
                override fun stop() { stopped = true }
                override fun release() { released = true }
            }
        }
        val file = controller.start()
        assertTrue(controller.isRecording)
        assertEquals(".m4a", file.extension.let { ".$it" })
        assertEquals(file, controller.stop())
        assertTrue(stopped && released)
        assertFalse(controller.isRecording)
        assertTrue(file.exists())
    }

    @Test fun startFailureReleasesAndDeletesPartialRecording() {
        var released = false
        val controller = AudioRecordingController(temporary.root, { true }) { file ->
            object : AudioRecordingController.Recorder {
                override fun start() { file.writeText("partial"); throw IOException("prepare failed") }
                override fun stop() = Unit
                override fun release() { released = true }
            }
        }
        assertThrows(IOException::class.java) { controller.start() }
        assertTrue(released)
        assertEquals(0, temporary.root.listFiles()?.size ?: 0)
    }

    @Test fun cancelReleasesAndDeletesRecordingWithoutPublishingIt() {
        val controller = AudioRecordingController(temporary.root, { true }) { file ->
            object : AudioRecordingController.Recorder {
                override fun start() { file.writeText("temporary") }
                override fun stop() = Unit
                override fun release() = Unit
            }
        }
        val file = controller.start()
        controller.cancel()
        assertFalse(controller.isRecording)
        assertFalse(file.exists())
    }
}
