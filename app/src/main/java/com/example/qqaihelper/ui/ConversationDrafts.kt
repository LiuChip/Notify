package com.example.qqaihelper.ui

import android.content.Context
import android.os.Parcelable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel

/** Private, unsent text is independent of the model, the message log and the active tab. */
internal class ConversationDrafts(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("chat_drafts", Context.MODE_PRIVATE)

    fun read(session: String): String = preferences.getString(session, null).orEmpty()

    fun save(session: String, text: String) {
        if (text.isEmpty()) forget(session) else preferences.edit().putString(session, text).apply()
    }

    fun forget(session: String) = preferences.edit().remove(session).apply()
}

/** A system share can be delivered before the first conversation has finished loading. */
internal class ConversationComposerState(private val state: SavedStateHandle) : ViewModel() {
    var waiting: String
        get() = state.get<String>("waiting").orEmpty()
        set(value) { state["waiting"] = value }

    // A scroll position belongs to one conversation and survives tab switches and rotation.
    val readingPositions = mutableMapOf<String, Parcelable>()

    fun takeDraft(session: String, drafts: ConversationDrafts): String {
        val saved = drafts.read(session)
        if (waiting.isEmpty()) return saved
        val text = if (saved.isEmpty()) waiting else "$saved\n$waiting"
        drafts.save(session, text)
        waiting = ""
        return text
    }
}
