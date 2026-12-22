package com.example.qqaihelper.filter

import android.app.Notification
import android.content.Context
import android.os.Bundle
import android.text.SpannableString
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35])
class NotificationContentTest {
    private val day = LocalDate.of(2026, 12, 21)

    @Test fun plainTitleIsNotEvidenceOfSenderIdentity() {
        val entry = extract {
            putCharSequence(Notification.EXTRA_TITLE, SpannableString(" Bulletin "))
            putCharSequence(Notification.EXTRA_TEXT, "Meet at noon")
        }
        assertEquals(CapturedNotification("test.app", null, "Bulletin\nMeet at noon", day), entry)
    }

    @Test fun expandedTextReplacesPreviewAndKeepsTheSource() {
        val notification = Notification().apply {
            extras.putString(Notification.EXTRA_TITLE, "Course")
            extras.putString(Notification.EXTRA_TEXT, "Room…")
            extras.putCharSequence(Notification.EXTRA_BIG_TEXT, SpannableString("Room 302 at noon"))
        }
        assertEquals(CapturedNotification("QQ", null, "Course\nRoom 302 at noon", day),
            NotificationContent.extract(notification, "com.tencent.mobileqq", day))
    }

    @Test fun inboxLinesDoNotRepeatTitleBodyOrOtherExpandedFields() {
        val entry = extract {
            putString(Notification.EXTRA_TITLE, "Team")
            putString(Notification.EXTRA_CONVERSATION_TITLE, "Team")
            putString(Notification.EXTRA_BIG_TEXT, "Office\nLab")
            putCharSequenceArray(Notification.EXTRA_TEXT_LINES, arrayOf("Office", "", "Lab", "Lab"))
            putString(Notification.EXTRA_TEXT, "Lab")
        }
        assertEquals("Team\nOffice\nLab", entry?.message)
        assertEquals("First\nSecond", extract {
            putString(Notification.EXTRA_TEXT, "2 messages")
            putCharSequenceArray(Notification.EXTRA_TEXT_LINES, arrayOf("First", "Second"))
        }?.message)
    }

    @Test fun messagingStyleKeepsConversationAndDistinctSendersWithoutReplayingHistory() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun person(name: String) = Person.Builder().setName(name).build()
        val style = NotificationCompat.MessagingStyle(person("Self"))
            .setConversationTitle("Class")
            .setGroupConversation(true)
            .addHistoricMessage(NotificationCompat.MessagingStyle.Message("Old", 1, person("Alice")))
            .addMessage("Room 3", 2, person("Alice"))
            .addMessage("Room 3", 3, person("Bob"))
        val notification = NotificationCompat.Builder(context, "test").setStyle(style).build()
        notification.extras.putString(Notification.EXTRA_TITLE, "Class")
        notification.extras.putString(Notification.EXTRA_TEXT, "Room 3")
        val entry = NotificationContent.extract(notification, "test.app", day)
        assertEquals("Class\nAlice：Room 3\nBob：Room 3", entry?.message)
        assertEquals("Bob", entry?.sender)
    }

    @Test fun emptyOrMalformedExtrasFallBackWithoutInventingContent() {
        assertNull(extract { putString(Notification.EXTRA_TEXT, "  ") })
        assertNull(extract { putString(Notification.EXTRA_CONVERSATION_TITLE, "Empty chat") })
        assertEquals("Only title", extract { putString(Notification.EXTRA_TITLE, "Only title") }?.message)
        assertEquals("Fallback", extract {
            putInt(Notification.EXTRA_TITLE, 14)
            putParcelableArray(Notification.EXTRA_MESSAGES, arrayOf(Bundle()))
            putString(Notification.EXTRA_TEXT, "Fallback")
        }?.message)
    }

    @Test fun bareMessageBundlesAreReadEvenWithoutAStyleOrUser() {
        val first = Bundle().apply {
            putCharSequence("sender", "Eve")
            putCharSequence("text", "Earlier")
            putLong("time", 1)
        }
        val last = Bundle(first).apply {
            putCharSequence("text", "Latest")
            putLong("time", 2)
        }
        val entry = extract {
            putParcelableArray(Notification.EXTRA_MESSAGES, arrayOf(first, Bundle(), first, last))
            putString(Notification.EXTRA_TEXT, "Latest")
        }
        assertEquals("Eve：Earlier\nEve：Latest", entry?.message)
        assertEquals("Eve", entry?.sender)
    }

    @Test fun boundedInboxKeepsTheMostRecentLine() {
        val entry = extract {
            putString(Notification.EXTRA_TITLE, "Class")
            putCharSequenceArray(Notification.EXTRA_TEXT_LINES, arrayOf("x".repeat(9000), "Changed room"))
        }
        val text = checkNotNull(entry).message
        assertTrue(text.length <= 8192)
        assertTrue(text.startsWith("Class\n"))
        assertTrue(text.endsWith("Changed room"))
    }

    private fun extract(fill: Bundle.() -> Unit) =
        NotificationContent.extract(Notification().apply { extras.fill() }, "test.app", day)
}
