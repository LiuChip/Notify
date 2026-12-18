package com.example.qqaihelper.input

import android.net.Uri
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** Checks the URI's leading signature before handing it to the selected provider. */
internal class ValidatingAudioTranscriber(
    private val openStream: (Uri) -> InputStream?,
    private val provider: AudioTranscriber
) : AudioTranscriber {
    override suspend fun transcribe(uri: Uri): String {
        withContext(Dispatchers.IO) {
            val stream = openStream(uri) ?: throw IOException("Unable to read audio file")
            if (stream.use(AudioFormat::detect) == null) {
                throw IOException("Select a WAV or M4A audio file")
            }
        }
        coroutineContext.ensureActive()
        return provider.transcribe(uri)
    }
}
