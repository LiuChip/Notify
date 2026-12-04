package com.example.qqaihelper.input

/** A transcription provider. Implementations own any audio transport or local inference. */
interface AudioTranscriber {
    suspend fun transcribe(uri: String): String
}
