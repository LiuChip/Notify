package com.example.qqaihelper.input

import android.net.Uri

/** A transcription provider. Implementations own any audio transport or local inference. */
interface AudioTranscriber {
    suspend fun transcribe(uri: Uri): String
}
