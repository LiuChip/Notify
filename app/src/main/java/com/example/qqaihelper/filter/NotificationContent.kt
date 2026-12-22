package com.example.qqaihelper.filter

import android.app.Notification
import android.os.Bundle
import androidx.core.app.NotificationCompat
import com.example.qqaihelper.MessageFilter
import java.time.LocalDate

/** Read only the current, system-supplied notification. Never look up conversation history. */
internal object NotificationContent {
    private const val MAX_MESSAGES = 25
    private const val MAX_CONTENT = 8192
    private const val MAX_NAME = 256

    fun extract(notification: Notification, packageName: String, day: LocalDate): CapturedNotification? {
        val extras = notification.extras ?: return null
        fun field(key: String, limit: Int = MAX_CONTENT) = read { extras.getCharSequence(key).clean(limit) }

        val messages = read { currentMessages(extras) }.orEmpty()
        val title = field(Notification.EXTRA_TITLE_BIG, MAX_NAME) ?: field(Notification.EXTRA_TITLE, MAX_NAME)
        val conversation = field(Notification.EXTRA_CONVERSATION_TITLE, MAX_NAME)
        val expanded = field(Notification.EXTRA_BIG_TEXT)
        val lines = read { extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES) }
            ?.takeLast(MAX_MESSAGES)?.mapNotNull { it.clean(MAX_CONTENT) }.orEmpty()

        // Collapsed text is commonly the last message or a count. Prefer the richest
        // representation and keep a sender per line when more than one person spoke.
        val body = when {
            messages.isNotEmpty() -> messages.map { it.render() }
            expanded != null -> listOf(expanded)
            lines.isNotEmpty() -> lines.distinct()
            else -> listOfNotNull(field(Notification.EXTRA_TEXT))
        }
        if (title == null && body.isEmpty()) return null
        val headers = listOfNotNull(conversation, title).distinct().filterNot { header ->
            header in body || messages.any { header == it.sender || header == it.text }
        }
        val header = headers.joinToString("\n")
        val available = MAX_CONTENT - header.length - if (header.isEmpty()) 0 else 1
        val joined = body.joinToString("\n")
        val text = if (body.size > 1) joined.takeLast(available) else joined.take(available)
        val content = listOf(header, text).filter(String::isNotEmpty).joinToString("\n")
        val app = MessageFilter.resolveSourceApp(packageName)
            .takeUnless { it == MessageFilter.UNKNOWN_APP } ?: packageName
        // A generic title or a conversation name does not identify a person.
        return CapturedNotification(app, messages.lastOrNull()?.sender, content, day)
    }

    // Some apps omit the style metadata. Give AndroidX just the public message
    // array and its style, without copying any historic messages or other extras.
    @Suppress("DEPRECATION")
    private fun currentMessages(source: Bundle): List<Message> {
        val raw = source.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return emptyList()
        val current = Notification()
        current.extras.putString(Notification.EXTRA_TEMPLATE, Notification.MessagingStyle::class.java.name)
        current.extras.putParcelableArray(Notification.EXTRA_MESSAGES, raw.takeLast(MAX_MESSAGES).toTypedArray())
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(current)
        return style?.messages.orEmpty().mapNotNull { message ->
            val text = message.text.clean(MAX_CONTENT) ?: return@mapNotNull null
            Message(message.person?.name.clean(MAX_NAME), text, message.timestamp)
        }.distinct()
    }

    private data class Message(val sender: String?, val text: String, val timestamp: Long) {
        fun render() = if (sender == null) text else "$sender：$text"
    }

    private fun CharSequence?.clean(limit: Int) = this?.take(limit)?.toString()?.trim()?.ifEmpty { null }

    // Third-party extras can contain an unexpected type or an unreadable Parcelable.
    private inline fun <T> read(block: () -> T): T? = try {
        block()
    } catch (_: RuntimeException) {
        null
    }
}
