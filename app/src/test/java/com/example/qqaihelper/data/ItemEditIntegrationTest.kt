package com.example.qqaihelper.data

import android.content.Context
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.ui.ItemEditViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ItemEditIntegrationTest {
    private lateinit var graph: AppGraph
    private lateinit var context: Context
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        graph = AppGraph(context, object : Clock { override fun now() = this@ItemEditIntegrationTest.now })
    }

    @Test
    fun itemEditorLoadsOriginalSourceAndNotificationChangeHistory() {
        val due = ScheduleTime.iso(now + day)
        val itemId = graph.items.create(
            Item(
                id = 0,
                eventId = null,
                type = ItemType.SCHEDULE,
                title = "Team review",
                due = due,
                dueInferred = false,
                dueRaw = null,
                nextOccurrence = null,
                rrule = null,
                done = false,
                content = "Initial room",
                sourceItems = null,
                mergedInto = null,
                deletedAt = null,
                sourceApp = "com.calendar.source",
                sourceSender = "Alex",
                importance = null,
                aiCreated = true,
                createdAt = ScheduleTime.iso(now),
                updatedAt = null,
                dueAt = due,
            ),
            now,
        )
        graph.items.applyNotificationChange(
            id = itemId,
            kind = NotificationChangeKind.SUPPLEMENT,
            sourceApp = "com.chat.source",
            sourceSender = "Morgan",
            now = now + 1,
        ) { it.copy(content = "Initial room\n\nBring the report") }

        val editor = ItemEditViewModel(graph, itemId, SavedStateHandle())
        await { editor.state.value.draft != null || editor.state.value.error != null }

        assertEquals(null, editor.state.value.error)
        assertEquals("com.calendar.source", editor.state.value.sourceApp)
        assertEquals("Alex", editor.state.value.sourceSender)
        assertEquals("notification_supplement", editor.state.value.changeHistory.first().action)
        assertEquals("com.chat.source", editor.state.value.changeHistory.first().source)
        assertEquals("notification", editor.state.value.changeHistory.first().actor)
        assertEquals("created", editor.state.value.changeHistory.last().action)
    }

    @After
    fun tearDown() {
        com.example.qqaihelper.HomeActivity.resetGraphForTests()
        graph.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun confirmingAllDayChatDraftCreatesOneEventWithItsOriginalWindow() {
        val start = ScheduleTime.iso(now - day)
        val end = ScheduleTime.iso(now + 4 * day)
        val draftId = graph.drafts.insertDraft(
            "TEXT", "活动", """{"all_day_start":"$start","action":"create","confidence":0.4,"reason":"test","title":"活动","due_text":"$end","type":"schedule"}""",
            "待确认", now
        )
        val editor = openDraft(draftId)
        assertEquals(0, graph.events.listWithSummary().size)
        editor.save()
        await { editor.state.value.saved || editor.state.value.error != null }
        val item = graph.items.search("活动").single()
        val event = checkNotNull(graph.events.get(checkNotNull(item.eventId)))
        assertEquals(start, event.startAt)
        assertEquals(end, event.endAt)
        assertEquals(end, item.due)
        assertEquals("applied", draftStatus(draftId))
    }

    @Test
    fun confirmingNotificationDraftOpensEditableFormAndAppliesItemOnlyOnSave() {
        val due = now + 3 * day
        val draftId = graph.drafts.insertDraft(
            "NOTIFICATION", "tomorrow: prepare demo",
            """{"action":"create","confidence":0.5,"reason":"test proposal","title":"Prepare demo","due_text":"${ScheduleTime.iso(due)}","due_raw":"tomorrow","type":"task","content":"Bring slides"}""",
            "low confidence", now
        )
        val editor = ItemEditViewModel(
            graph, 0L, SavedStateHandle(), sourceDraftId = draftId
        )
        await { editor.state.value.draft != null || editor.state.value.error != null }

        assertEquals(null, editor.state.value.error)
        assertEquals("Prepare demo", editor.state.value.draft?.title)
        assertEquals(ItemType.TASK, editor.state.value.draft?.type)
        assertEquals(due, editor.state.value.draft?.due)
        assertEquals("Bring slides", editor.state.value.draft?.content)
        assertEquals("pending", draftStatus(draftId))
        assertEquals(0, graph.items.search("Prepare demo").size)

        editor.setTitle("Prepare product demo")
        editor.save()
        await { editor.state.value.saved || editor.state.value.error != null }

        assertEquals(null, editor.state.value.error)
        val saved = graph.items.search("Prepare product demo").single()
        assertEquals(ItemType.TASK, saved.type)
        assertEquals(ScheduleTime.iso(due), saved.due)
        assertEquals("tomorrow", saved.dueRaw)
        assertEquals("Bring slides", saved.content)
        assertEquals(false, saved.aiCreated)
        assertEquals("applied", draftStatus(draftId))
        assertEquals("Prepare product demo", saved.eventId?.let(graph.events::get)?.title)
    }

    @Test
    fun zeroItemIdOpensNewScheduleDraftAndSaveCreatesAnItem() {
        val editor = ItemEditViewModel(graph, 0L, SavedStateHandle())
        await { editor.state.value.draft != null || editor.state.value.error != null }

        assertEquals(null, editor.state.value.error)
        assertEquals(ItemType.SCHEDULE, editor.state.value.draft?.type)
        assertEquals(null, editor.state.value.draft?.due)

        editor.setTitle("创建按钮测试会议")
        editor.setDue(now + 3 * day)
        editor.save()
        await { editor.state.value.saved || editor.state.value.error != null }

        assertEquals(null, editor.state.value.error)
        val saved = graph.items.search("创建按钮测试会议").single()
        assertEquals(ItemType.SCHEDULE, saved.type)
        assertEquals(ScheduleTime.iso(now + 3 * day), saved.due)
        assertEquals(null, saved.eventId)
        assertEquals(false, saved.aiCreated)
    }

    @Test
    fun deletingAnItemMovesItToRecycleBinAndUndoRestoresIt() {
        val original = createItem()
        val editor = open(original.id)
        await { editor.state.value.draft != null || editor.state.value.error != null }

        editor.setTitle("Unsaved draft")
        assertEquals(original.title, editor.state.value.persistedTitle)
        editor.delete()
        await { editor.state.value.deleted || editor.state.value.error != null }

        assertEquals(null, editor.state.value.error)
        assertEquals(original.id, editor.state.value.deletedItemId)
        editor.setTitle("Post-delete edit")
        editor.save()
        assertEquals("Unsaved draft", editor.state.value.draft?.title)
        assertEquals(false, editor.state.value.saving)
        assertEquals(false, graph.items.deleteAvailable(original.id, now + 1))
        assertEquals(original.title, graph.recycleBin.list().single().title)
        assertEquals(false, graph.items.search(original.title).any { it.id == original.id })
        assertEquals(original.id, graph.recycleBin.list().single().id)
        assertEquals(true, graph.recycleBin.restore(original.id, now + 1))
        assertEquals(null, graph.items.get(original.id)?.deletedAt)
        assertEquals(true, graph.items.search(original.title).any { it.id == original.id })
    }

    @Test
    fun staleDeletionConfirmationCannotRemoveRenamedItem() {
        val original = createItem()
        assertEquals(false, graph.items.deleteAvailable(original.id, now, "Different title"))
        assertEquals(null, graph.items.get(original.id)?.deletedAt)
        assertEquals(true, graph.recycleBin.list().isEmpty())
    }

    @Test
    fun cancelingOrInvalidatingDraftEditorKeepsProposalPendingAndWritesNothing() {
        val draftId = graph.drafts.insertDraft(
            "NOTIFICATION", "unclear reminder",
            """{"action":"create","confidence":0.5,"reason":"test proposal","title":"Call back","type":"task"}""",
            "missing date", now
        )
        val editor = ItemEditViewModel(
            graph, 0L, SavedStateHandle(), sourceDraftId = draftId
        )
        await { editor.state.value.draft != null || editor.state.value.error != null }
        assertEquals(null, editor.state.value.error)
        assertEquals(null, editor.state.value.draft?.due)
        assertEquals(false, editor.state.value.draft?.dueInferred)
        assertEquals(null, editor.state.value.dueRaw)
        assertEquals("pending", draftStatus(draftId))
        assertEquals(0, graph.items.search("Call back").size)
        assertEquals(0, graph.events.listWithSummary().size)

        editor.setDue(null)
        editor.save()
        assertEquals(ItemEditViewModel.Error.REMINDER_REQUIRED, editor.state.value.error)
        assertEquals("pending", draftStatus(draftId))
        assertEquals(0, graph.items.search("Call back").size)
    }

    @Test
    fun undatedTaskRequiresAndPersistsAWeeklyLocalReminder() {
        val editor = ItemEditViewModel(graph, 0L, SavedStateHandle())
        await { editor.state.value.draft != null }
        editor.setTitle("Submit application")
        editor.setType(ItemType.TASK)
        editor.save()
        assertEquals(ItemEditViewModel.Error.REMINDER_REQUIRED, editor.state.value.error)
        assertEquals(0, graph.items.search("Submit application").size)

        val trigger = now + day
        editor.setReminderAt(trigger)
        editor.setReminderFrequency("WEEKLY")
        editor.save()
        await { editor.state.value.saved || editor.state.value.error != null }
        assertEquals(null, editor.state.value.error)

        val item = graph.items.search("Submit application").single()
        assertEquals(null, item.dueAt)
        val reminder = com.example.qqaihelper.reminder.ReminderStore.list(graph.helper.readableDatabase, item.id).single()
        assertEquals(true, reminder.explicit)
        assertEquals(ScheduleTime.iso(trigger), reminder.triggerAt)
        assertEquals("FREQ=WEEKLY;BYDAY=${java.time.Instant.ofEpochMilli(trigger).atZone(java.time.ZoneId.systemDefault()).dayOfWeek.name.take(2)}", reminder.recurrenceRule)
        assertEquals("scheduled", reminder.status)
    }

    @Test
    fun editorCanTurnOffOneExistingReminderWithoutChangingItsItem() {
        val item = Item(
            id = 0, eventId = null, type = ItemType.TASK, title = "Renew passport",
            due = "", dueInferred = false, dueRaw = null, nextOccurrence = null, rrule = null,
            done = false, content = null, sourceItems = null, mergedInto = null, deletedAt = null,
            sourceApp = null, sourceSender = null, importance = null, aiCreated = false,
            createdAt = ScheduleTime.iso(now), updatedAt = null, dueAt = null,
        )
        val itemId = graph.items.create(
            item, now,
            listOf(com.example.qqaihelper.reminder.ReminderStore.Spec(ScheduleTime.iso(now + day))),
        )
        val reminderId = com.example.qqaihelper.reminder.ReminderStore.list(graph.helper.readableDatabase, itemId)
            .single { it.explicit }.id
        val editor = open(itemId)
        await { editor.state.value.draft != null || editor.state.value.error != null }
        assertEquals(null, editor.state.value.error)
        assertEquals(1, editor.state.value.reminders.size)

        editor.cancelReminder(reminderId)
        await { editor.state.value.reminders.isEmpty() }

        assertEquals("canceled", com.example.qqaihelper.reminder.ReminderStore.get(
            graph.helper.readableDatabase, reminderId
        )?.status)
        assertEquals("Renew passport", graph.items.get(itemId)?.title)
    }

    @Test
    fun editorCanTurnOffAutomaticDeadlineReminder() {
        val deadline = now + day
        val item = Item(
            id = 0, eventId = null, type = ItemType.TASK, title = "Submit renewal",
            due = ScheduleTime.iso(deadline), dueInferred = false, dueRaw = null,
            nextOccurrence = null, rrule = null, done = false, content = null, sourceItems = null,
            mergedInto = null, deletedAt = null, sourceApp = null, sourceSender = null,
            importance = null, aiCreated = false, createdAt = ScheduleTime.iso(now),
            updatedAt = null, dueAt = ScheduleTime.iso(deadline),
        )
        val itemId = graph.items.create(item, now)
        val automatic = com.example.qqaihelper.reminder.ReminderStore.list(graph.helper.readableDatabase, itemId)
            .single { !it.explicit }
        val editor = open(itemId)
        await { editor.state.value.draft != null || editor.state.value.error != null }
        assertEquals(false, automatic.explicit)

        editor.cancelReminder(automatic.id)
        await { editor.state.value.reminders.none { it.id == automatic.id } }

        assertEquals("canceled", com.example.qqaihelper.reminder.ReminderStore.get(
            graph.helper.readableDatabase, automatic.id
        )?.status)
    }

    @Test
    fun savingTwoEditorsCreatesOnlyOneEventAndItem() {
        val draftId = createNotificationDraft("Renew pass")
        val firstEditor = openDraft(draftId)
        val secondEditor = openDraft(draftId)

        firstEditor.save()
        secondEditor.save()
        await {
            listOf(firstEditor, secondEditor).all { editor ->
                editor.state.value.saved || editor.state.value.error != null
            }
        }

        val states = listOf(firstEditor.state.value, secondEditor.state.value)
        assertEquals(1, states.count { it.saved })
        assertEquals(1, states.count { it.error == ItemEditViewModel.Error.UNAVAILABLE })
        assertEquals("applied", draftStatus(draftId))
        assertEquals(1, graph.events.listWithSummary().size)
        assertEquals(1, graph.items.search("Renew pass").size)
    }

    @Test
    fun itemInsertFailureRollsBackEventAndKeepsDraftPendingForRetry() {
        val draftId = createNotificationDraft("Reserve seats")
        val editor = openDraft(draftId)
        val db = graph.helper.writableDatabase
        db.execSQL(
            """CREATE TRIGGER reject_draft_item BEFORE INSERT ON item
               BEGIN SELECT RAISE(ABORT, 'forced item failure'); END"""
        )

        editor.save()
        await { editor.state.value.error != null || editor.state.value.saved }
        assertEquals(false, editor.state.value.saved)
        assertEquals("pending", draftStatus(draftId))
        assertEquals(0, graph.events.listWithSummary().size)
        assertEquals(0, graph.items.search("Reserve seats").size)

        db.execSQL("DROP TRIGGER reject_draft_item")
        editor.save()
        await { editor.state.value.error != null || editor.state.value.saved }
        assertEquals(true, editor.state.value.saved)
        assertEquals("applied", draftStatus(draftId))
        assertEquals(1, graph.events.listWithSummary().size)
        assertEquals(1, graph.items.search("Reserve seats").size)
    }

    private fun createNotificationDraft(title: String) = graph.drafts.insertDraft(
        "NOTIFICATION", title,
        org.json.JSONObject().put("action", "create").put("confidence", 0.5)
            .put("reason", "test proposal").put("title", title).toString(),
        "low confidence", now
    )

    private fun openDraft(id: Long): ItemEditViewModel = ItemEditViewModel(
        graph, 0L, SavedStateHandle(), sourceDraftId = id
    ).also { editor -> await { editor.state.value.draft != null } }

    private fun draftStatus(id: Long): String? = graph.helper.readableDatabase.rawQuery(
        "SELECT status FROM draft WHERE id = ?", arrayOf(id.toString())
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

    @Test
    fun reopensSavedFieldsAndKeepsOriginalSourceMetadata() {
        val original = createItem()
        val eventId = graph.events.create(Event(0, "Trip", null, "active", null, null, null, original.createdAt, null), now)
        val editor = open(original.id)
        val due = now + 2 * day
        editor.setTitle("  Train tickets  ")
        editor.setType(ItemType.TASK)
        editor.setDue(due)
        editor.setEvent(eventId)
        editor.setContent("Book two seats\nKeep this line")
        editor.save()
        await { editor.state.value.saved }

        val reopened = open(original.id).state.value.draft
        assertEquals("Train tickets", reopened?.title)
        assertEquals(ItemType.TASK, reopened?.type)
        assertEquals(due, reopened?.due)
        assertEquals(eventId, reopened?.eventId)
        assertEquals("Book two seats\nKeep this line", reopened?.content)
        assertEquals(false, reopened?.dueInferred)
        assertEquals(
            original.copy(title = "Train tickets", type = ItemType.TASK, eventId = eventId,
                due = ScheduleTime.iso(due), dueInferred = false, content = "Book two seats\nKeep this line",
                dueAt = ScheduleTime.iso(due),
                aiCreated = false, updatedAt = ScheduleTime.iso(now)),
            graph.items.get(original.id)
        )
    }

    @Test
    fun invalidFieldsAndMissingEventDoNotPartiallySave() {
        val original = createItem()
        val editor = open(original.id)
        editor.setTitle("  ")
        editor.save()
        assertEquals(ItemEditViewModel.Error.TITLE, editor.state.value.error)
        editor.setTitle("Changed")
        editor.setDue(null)
        editor.save()
        assertEquals(ItemEditViewModel.Error.DUE, editor.state.value.error)
        editor.setDue(now + 2 * day)
        editor.setEvent(Long.MAX_VALUE)
        editor.setType(ItemType.TASK)
        editor.save()
        await { editor.state.value.error == ItemEditViewModel.Error.EVENT }
        assertEquals(original, graph.items.get(original.id))
        assertEquals(null, pendingAlarm(original.id))
    }

    @Test
    fun switchingToTaskSchedulesAndSwitchingToMemoCancelsTheReminder() {
        val original = createItem()
        val editor = open(original.id)
        editor.setType(ItemType.TASK)
        editor.save()
        await { editor.state.value.saved }
        org.junit.Assert.assertNotNull(pendingAlarm(original.id))
        assertEquals(true, hasReminderRow(original.id))
        val reopened = open(original.id)
        reopened.setType(ItemType.MEMO)
        reopened.save()
        await { reopened.state.value.saved }
        assertEquals(null, pendingAlarm(original.id))
        assertEquals(false, hasReminderRow(original.id))
    }

    @Test
    fun cleanProcessRestorationUsesLatestDatabaseRowAsMergeBaseline() {
        val original = createItem()
        val handle = SavedStateHandle()
        open(original.id, handle)
        graph.items.update(original.copy(title = "Concurrent title"), now)

        val restored = open(original.id, SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) }))
        assertEquals("Concurrent title", restored.state.value.draft?.title)
        graph.items.update(original, now + 1)
        restored.setContent("My independent content edit")
        restored.save()
        await { restored.state.value.saved || restored.state.value.error != null }

        val saved = requireNotNull(graph.items.get(original.id))
        assertEquals("Clean restoration must use the displayed row as its merge baseline", original.title, saved.title)
        assertEquals("My independent content edit", saved.content)
    }

    @Test
    fun unchangedDelayedTaskReminderSurvivesAnUnrelatedEdit() {
        val trigger = System.currentTimeMillis() + day
        val task = createItem().copy(type = ItemType.TASK, due = ScheduleTime.iso(trigger))
        graph.items.update(task, trigger - 1)
        assertEquals(true, hasReminderRow(task.id))

        graph.items.update(task.copy(title = "Cosmetic edit"), trigger + 1)

        assertEquals("A delayed alarm for an unchanged eligible task must remain persisted", true, hasReminderRow(task.id))
        assertEquals("scheduled", graph.helper.readableDatabase.rawQuery(
            "SELECT status FROM reminder WHERE item_id = ?", arrayOf(task.id.toString())
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null })
    }

    @Test
    fun restoringDraftKeepsShortcutConfirmationUntilSaved() {
        val original = createItem()
        val handle = SavedStateHandle()
        val editor = open(original.id, handle)
        editor.setTitle("Unsaved")
        editor.applyShortcut(ItemEditViewModel.Shortcut.SIX_MONTHS)
        val expected = editor.state.value.draft
        assertEquals(original, graph.items.get(original.id))
        val restored = open(original.id, SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) }))
        assertEquals(expected, restored.state.value.draft)
        restored.save()
        await { restored.state.value.saved }
        assertEquals(false, graph.items.get(original.id)?.dueInferred)
        assertEquals("soon", graph.items.get(original.id)?.dueRaw)
    }

    @Test
    fun scheduleRowAndInferredBadgeOpenTheSameEditorInDifferentModes() {
        val original = createItem()
        org.robolectric.Robolectric.buildActivity(com.example.qqaihelper.HomeActivity::class.java).setup().use { controller ->
            val home = controller.get()
            home.findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(com.example.qqaihelper.R.id.bottomNav)
                .selectedItemId = com.example.qqaihelper.R.id.schedule
            home.supportFragmentManager.executePendingTransactions()
            val outer = home.findViewById<androidx.recyclerview.widget.RecyclerView>(com.example.qqaihelper.R.id.scheduleList)
            val events = outer.adapter as com.example.qqaihelper.ui.ScheduleAdapter
            await { events.itemCount == 1 }
            // Bind a real group and its row through the ScheduleFragment's adapter and callbacks.
            val eventHolder = events.onCreateViewHolder(outer, 0).also { events.onBindViewHolder(it, 0) }
            val inner = eventHolder.itemView.findViewById<androidx.recyclerview.widget.RecyclerView>(com.example.qqaihelper.R.id.eventItems)
            val items = inner.adapter as com.example.qqaihelper.ui.ScheduleItemAdapter
            await { items.itemCount == 1 }
            val row = items.onCreateViewHolder(inner, 0).also { items.onBindViewHolder(it, 0) }.itemView
            val badge = row.findViewById<android.view.View>(com.example.qqaihelper.R.id.scheduleItemInferred)
            fun assertEditorIntent(confirm: Boolean) {
                val opened = requireNotNull(shadowOf(home).nextStartedActivity)
                assertEquals(com.example.qqaihelper.ui.ItemEditActivity::class.java.name, opened.component?.className)
                assertEquals(original.id, opened.getLongExtra(com.example.qqaihelper.ui.ItemEditActivity.EXTRA_ITEM_ID, -1))
                assertEquals(confirm, opened.getBooleanExtra("confirm_inferred", false))
            }
            assertEquals(true, row.performClick())
            assertEditorIntent(false)
            assertEquals(android.view.View.VISIBLE, badge.visibility)
            assertEquals(true, badge.performClick())
            assertEditorIntent(true)
        }
    }

    @Test
    fun badgeEntryRestoresDialogAndDraftAcrossActivityRecreation() {
        val original = createItem()
        val intent = com.example.qqaihelper.ui.ItemEditActivity.createIntent(context, original.id, confirmInferred = true)
        org.robolectric.Robolectric.buildActivity(com.example.qqaihelper.ui.ItemEditActivity::class.java, intent)
            .setup().use { controller ->
                fun editorTitle() = controller.get().findViewById<android.widget.EditText>(com.example.qqaihelper.R.id.itemEditTitle)
                fun picker() = controller.get().supportFragmentManager.fragments
                    .filterIsInstance<com.example.qqaihelper.ui.ItemEditPickerDialog>().singleOrNull()
                await { picker()?.dialog?.isShowing == true }
                controller.recreate()
                await { picker()?.dialog?.isShowing == true }
                val dialog = picker()?.dialog as androidx.appcompat.app.AlertDialog
                dialog.listView.performItemClick(null, 1, dialog.listView.adapter.getItemId(1))
                editorTitle().setText("Still unsaved")
                controller.recreate()
                await { editorTitle().text.toString() == "Still unsaved" }
                assertEquals(original, graph.items.get(original.id))
                controller.get().findViewById<android.view.View>(com.example.qqaihelper.R.id.itemEditSave).performClick()
                await { controller.get().isFinishing }
                assertEquals(android.app.Activity.RESULT_OK, shadowOf(controller.get()).resultCode)
                assertEquals("Still unsaved", graph.items.get(original.id)?.title)
                assertEquals(false, graph.items.get(original.id)?.dueInferred)
            }
    }

    @Test
    fun restoredEditorMergesOnlyDirtyFields() {
        val original = createItem()
        val handle = SavedStateHandle()
        open(original.id, handle).setTitle("Manual title")
        graph.items.update(original.copy(content = "Concurrent content", dueInferred = false), now)

        val restored = open(original.id, SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) }))
        restored.save()
        await { restored.state.value.saved }
        assertEquals("Manual title", graph.items.get(original.id)?.title)
        assertEquals("Concurrent content", graph.items.get(original.id)?.content)
        assertEquals(false, graph.items.get(original.id)?.dueInferred)
    }

    @Test
    fun rejectsConflictingFieldAfterDraftRestoration() {
        val original = createItem()
        val handle = SavedStateHandle()
        open(original.id, handle).setTitle("My title")
        graph.items.update(original.copy(title = "Other title"), now)
        val restored = open(original.id, SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) }))

        restored.save()
        await { restored.state.value.saved || restored.state.value.error != null }
        assertEquals("CONFLICT", restored.state.value.error?.name)
        assertEquals("Other title", graph.items.get(original.id)?.title)
        assertEquals("My title", restored.state.value.draft?.title)
    }

    @Test
    fun manuallyEditedAiItemIsNotUndone() {
        val original = createItem()
        val db = graph.helper.writableDatabase
        db.execSQL("INSERT INTO change_transaction (id, status, created_at, applied_at) VALUES ('batch', 'applied', ?, ?)",
            arrayOf(original.createdAt, original.createdAt))
        db.execSQL("INSERT INTO audit_log (action, item_id, transaction_id, created_at) VALUES ('ai_create', ?, 'batch', ?)",
            arrayOf(original.id, original.createdAt))
        val editor = open(original.id)
        editor.setContent("Manual content")
        editor.save()
        await { editor.state.value.saved }

        assertEquals(0, AiUndoRepository(context, graph.helper, graph.clock).undoLatestBatch())
        assertEquals(null, graph.items.get(original.id)?.deletedAt)
    }

    @Test
    fun rejectsDueOutsideRecurrenceEndWithoutChangingReminder() {
        val original = createItem().copy(type = ItemType.TASK, rrule = "FREQ=DAILY;UNTIL=${ScheduleTime.iso(now + 2 * day)}",
            nextOccurrence = ScheduleTime.iso(now + day))
        graph.items.update(original, now)
        val editor = open(original.id)
        editor.setDue(now + 3 * day)
        editor.save()
        await { editor.state.value.saved || editor.state.value.error != null }

        assertEquals("RECURRENCE", editor.state.value.error?.name)
        assertEquals(original, graph.items.get(original.id))
        assertEquals(true, hasReminderRow(original.id))
    }

    @Test
    fun thisWeekShortcutSelectsSundayOfCurrentLocalWeek() {
        val original = createItem()
        val zone = java.time.ZoneId.of("UTC")
        val editor = ItemEditViewModel(graph, original.id, SavedStateHandle(), zone)
        await { editor.state.value.draft != null }
        editor.applyShortcut(ItemEditViewModel.Shortcut.WEEK)
        val localDay = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val nextSunday = localDay.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SUNDAY))
        assertEquals(nextSunday.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1, editor.state.value.draft?.due)
    }

    @Test
    fun longRowsBoundPreviewsAndClearRecycledNotes() {
        val themed = androidx.appcompat.view.ContextThemeWrapper(context, com.example.qqaihelper.R.style.Theme_QQAIHelper)
        val holder = com.example.qqaihelper.ui.ScheduleItemAdapter({ _, _ -> })
            .onCreateViewHolder(android.widget.FrameLayout(themed), 0)
        val item = createItem().copy(type = ItemType.TASK, title = "Long title ".repeat(45), content = "Notes ".repeat(120))
        holder.bind(item, { _, _ -> }, null)
        val title = holder.itemView.findViewById<android.widget.TextView>(com.example.qqaihelper.R.id.scheduleItemTitle)
        val note = holder.itemView.findViewById<android.widget.TextView>(com.example.qqaihelper.R.id.scheduleItemNote)
        assertEquals(2, title.maxLines)
        assertEquals(2, note.maxLines)
        assertEquals(item.content?.trim(), note.text.toString())
        assertEquals(true, holder.itemView.findViewById<android.widget.CheckBox>(
            com.example.qqaihelper.R.id.scheduleItemDone).contentDescription.contains(item.title))
        holder.bind(item.copy(content = null), { _, _ -> }, null)
        assertEquals(android.view.View.GONE, note.visibility)
        assertEquals("", note.text.toString())
    }

    @Test
    fun inferredRowShowsOriginalWordingAndClearsItWhenRecycled() {
        val activity = org.robolectric.Robolectric.buildActivity(com.example.qqaihelper.HomeActivity::class.java).get()
        val themed = androidx.appcompat.view.ContextThemeWrapper(activity, com.example.qqaihelper.R.style.Theme_QQAIHelper)
        val parent = android.widget.FrameLayout(themed)
        val holder = com.example.qqaihelper.ui.ScheduleItemAdapter({ _, _ -> }).onCreateViewHolder(parent, 0)
        val item = createItem()
        fun originalVisible() = (holder.itemView as android.view.ViewGroup).let { group ->
            fun contains(view: android.view.View): Boolean = view.visibility == android.view.View.VISIBLE &&
                ((view is android.widget.TextView && view.text.contains("soon")) ||
                    (view is android.view.ViewGroup && (0 until view.childCount).any { contains(view.getChildAt(it)) }))
            contains(group)
        }
        holder.bind(item, { _, _ -> }, null)
        assertEquals(true, originalVisible())
        holder.bind(item.copy(dueInferred = false), { _, _ -> }, null)
        assertEquals(false, originalVisible())
    }

    @Test
    fun archivedEventMakesTaskReminderIneligible() {
        val item = createItem()
        val event = graph.events.create(Event(0, "Trip", null, "active", null, null, null, item.createdAt, null), now)
        val task = item.copy(type = ItemType.TASK, eventId = event)
        graph.items.update(task, now)
        val scheduler = com.example.qqaihelper.reminder.ReminderScheduler(context)
        scheduler.sync(task)
        assertEquals(true, hasReminderRow(item.id))
        org.junit.Assert.assertNotNull(pendingAlarm(item.id))
        graph.events.archive(event, now)
        scheduler.sync(task)
        assertEquals(false, hasReminderRow(item.id))
        assertEquals(null, pendingAlarm(item.id))
        graph.events.unarchive(event, now)
        scheduler.reconcileEvent(event)
        assertEquals(true, hasReminderRow(item.id))
        org.junit.Assert.assertNotNull(pendingAlarm(item.id))
    }

    @Test
    fun stalePostCommitSnapshotCannotRestoreAlarmAfterTaskBecomesMemo() {
        val item = createItem()
        val scheduler = com.example.qqaihelper.reminder.ReminderScheduler(context)
        val staleTask = item.copy(type = ItemType.TASK)
        graph.items.update(staleTask, now)
        graph.items.update(item, now)
        scheduler.sync(staleTask)
        assertEquals(null, pendingAlarm(item.id))
    }

    @Test
    fun reminderAlarmExplicitlyTargetsReceiverAndCarriesItsScheduledTrigger() {
        val item = createItem().copy(type = ItemType.TASK)
        graph.items.update(item, now)
        com.example.qqaihelper.reminder.ReminderScheduler(context).sync(item)
        val pending = requireNotNull(pendingAlarm(item.id))
        val intent = shadowOf(pending).savedIntent
        assertEquals(com.example.qqaihelper.reminder.ReminderReceiver::class.java.name, intent.component?.className)
        assertEquals(ScheduleTime.epoch(item.due), intent.getLongExtra("triggerAt", -1L))
    }

    @Test
    fun receiverRejectsPreviousTriggerEvenWhenCurrentTaskIsStillUpcoming() {
        val nowMillis = System.currentTimeMillis()
        val due = nowMillis - 2_000
        val task = createItem().copy(type = ItemType.TASK, due = ScheduleTime.iso(due), dueAt = ScheduleTime.iso(due))
        graph.items.update(task, due - 1)
        val reminderId = com.example.qqaihelper.reminder.ReminderStore
            .list(graph.helper.readableDatabase, task.id).single { it.status == "scheduled" }.id
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
            .grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val notifier = shadowOf(context.getSystemService(android.app.NotificationManager::class.java))
        fun deliver(trigger: Long) {
            val receiver = com.example.qqaihelper.reminder.ReminderReceiver()
            val action = com.example.qqaihelper.reminder.ReminderScheduler.ACTION_REMINDER
            val completed = java.util.concurrent.atomic.AtomicBoolean(false)
            context.registerReceiver(receiver, android.content.IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
            try {
                context.sendOrderedBroadcast(android.content.Intent(action).setPackage(context.packageName)
                    .putExtra(com.example.qqaihelper.reminder.ReminderScheduler.EXTRA_ITEM_ID, task.id)
                    .putExtra(com.example.qqaihelper.reminder.ReminderScheduler.EXTRA_REMINDER_ID, reminderId)
                    .putExtra(com.example.qqaihelper.reminder.ReminderScheduler.EXTRA_TRIGGER_AT, trigger),
                    null, object : android.content.BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: android.content.Intent) { completed.set(true) }
                    }, null, 0, null, null)
                await { completed.get() }
            } finally {
                context.unregisterReceiver(receiver)
            }
        }
        deliver(due - 1_000)
        assertEquals(null, notifier.getNotification(task.id.hashCode()))
        deliver(due)
        org.junit.Assert.assertNotNull(notifier.getNotification(task.id.hashCode()))
    }

    private fun pendingAlarm(id: Long): android.app.PendingIntent? {
        val reminder = com.example.qqaihelper.reminder.ReminderStore
            .list(graph.helper.readableDatabase, id).firstOrNull { it.status == "scheduled" } ?: return null
        return android.app.PendingIntent.getBroadcast(
            context, if (reminder.explicit) reminder.requestCode else id.hashCode(),
            android.content.Intent(com.example.qqaihelper.reminder.ReminderScheduler.ACTION_REMINDER)
                .setPackage(context.packageName)
                .setClass(context, com.example.qqaihelper.reminder.ReminderReceiver::class.java)
                .setData(android.net.Uri.parse(if (reminder.explicit) "notify://reminder/${reminder.id}" else "notify://deadline/$id")),
            android.app.PendingIntent.FLAG_NO_CREATE or android.app.PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun hasReminderRow(id: Long): Boolean = graph.helper.readableDatabase.rawQuery(
        "SELECT 1 FROM reminder WHERE item_id = ?", arrayOf(id.toString())
    ).use { it.moveToFirst() }

    private fun open(id: Long, state: SavedStateHandle = SavedStateHandle()): ItemEditViewModel =
        ItemEditViewModel(graph, id, state).also { editor -> await { editor.state.value.draft != null } }

    private fun createItem(): Item {
        val item = Item(
            id = 0, eventId = null, type = ItemType.MEMO, title = "Travel",
            due = ScheduleTime.iso(now + day), dueInferred = true, dueRaw = "soon",
            nextOccurrence = null, rrule = null, done = false, content = "Original content",
            sourceItems = "[42]", mergedInto = null, deletedAt = null,
            sourceApp = "chat", sourceSender = "sender", importance = "high",
            aiCreated = true, createdAt = ScheduleTime.iso(now - day), updatedAt = null
        )
        return item.copy(id = graph.items.create(item, now))
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        error("Editor state did not settle")
    }
}
