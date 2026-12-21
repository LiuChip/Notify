package com.example.qqaihelper.input

import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.RejectedExecutionException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in only. Uses the upstream speech fixture in a disposable package, never the microphone. */
class OfflineSpeechDeviceTest {
    @Test fun decodesBothFormatsAndRecoversAfterCancellation() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineSpeech") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.github.liuchip.notify.automation")
        val root = File(context.filesDir, "qa-fixtures")
        val model = requireNotNull(WhisperModelStore(root).verifiedModel())
        val decoder = AndroidAudioPcmDecoder(context)
        fun audio(extension: String) = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", File(root, "jfk.$extension")
        )
        val wav = decoder.decode(audio("wav"))
        assertTrue(wav.size in 169_000..182_000 && wav.any { it > 0.01f })
        val repeated = FloatArray(wav.size * 6) { wav[it % wav.size] }
        val inference = launch(start = CoroutineStart.UNDISPATCHED) {
            NativeWhisper.transcribe(model.absolutePath, repeated)
        }
        delay(700)
        assertTrue(inference.isActive)
        inference.cancelAndJoin()
        assertTrue(inference.isCancelled)
        val transcriber = LocalWhisperTranscriber(context, WhisperModelStore(root))
        withTimeout(60_000) {
            while (true) {
                try {
                    val text = transcriber.transcribe(audio("m4a"))
                    assertTrue("Reference speech missing from transcript", text.contains("country", ignoreCase = true))
                    break
                } catch (failure: java.io.IOException) {
                    if (failure.cause !is RejectedExecutionException) throw failure
                    delay(100)
                }
            }
        }
    }
}
