package com.example.qqaihelper.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.reminder.ReminderStore
import com.example.qqaihelper.tools.ToolRepository
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatCapabilitiesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = com.example.qqaihelper.HomeActivity.graphFor(context)
    private val policy = ChatToolPolicy(context)
    private val space = ChatWorkspace(context, UUID.randomUUID().toString())
    private var allow = true
    private var beforeApproval: () -> Unit = {}
    private val prompts = mutableListOf<String>()
    private val catalog = ToolCatalog.chat(
        listOf(CreateScheduleTool(graph.decisionApplier, graph.clock, "测试输入")) +
            ChatCapabilities(graph, space, policy) { _, summary ->
                prompts.add(summary); beforeApproval(); allow
            }.tools(),
        policy,
    )

    @Before fun setup() {
        allow = true
        beforeApproval = {}
        prompts.clear()
        graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
        ChatCapability.entries.forEach { policy.setEnabled(it, true) }
    }

    @After fun close() {
        space.clear()
        graph.thirdPartyToolPolicy.disable()
        context.getSharedPreferences("chat_tools", 0).edit().clear().commit()
        graph.close()
        com.example.qqaihelper.HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    private suspend fun call(name: String, vararg fields: Pair<String, Any>) =
        catalog.dispatch(name, JSONObject(mapOf(*fields)))

    @Test fun gatesAreIndependentAndRecheckedAfterConfirmation() = runBlocking {
        context.getSharedPreferences("chat_tools", 0).edit().clear().commit()
        policy.setEnabled(ChatCapability.CREATE, false)
        assertTrue(catalog.modelToolsForPrompt().isEmpty())
        policy.setEnabled(ChatCapability.FILES, true)
        assertEquals(setOf("read_file", "list_files", "write_file"), catalog.modelToolsForPrompt().map { it.name }.toSet())
        beforeApproval = { policy.setEnabled(ChatCapability.FILES, false) }
        val error = runCatching { call("write_file", "name" to "a.txt", "content" to "hello") }.exceptionOrNull()
        assertTrue(error is AgentPermissionDenied)
        assertTrue(space.files().isEmpty())
    }

    @Test fun capabilityChecklistMatchesRegisteredToolsSchemasAndPermissionGroups() {
        val described = catalog.namesForPrompt()
        assertEquals(ChatCapability.byName.keys, described.map { it.name }.toSet())
        assertEquals(described.size, described.map { it.name }.toSet().size)
        for (tool in described) {
            assertTrue(tool.description.isNotBlank())
            val schema = JSONObject(tool.arguments)
            assertEquals("object", schema.getString("type"))
            val properties = schema.getJSONObject("properties")
            val required = schema.getJSONArray("required")
            for (index in 0 until required.length()) assertTrue(properties.has(required.getString(index)))
            assertEquals(false, schema.getBoolean("additionalProperties"))
            assertNotNull(ChatCapability.byName[tool.name])
        }

        val createSchedule = JSONObject(described.single { it.name == "create_schedule" }.arguments)
            .getJSONObject("properties").keys().asSequence().toSet()
        assertEquals(setOf("title", "type", "start_date", "start_time", "end_date", "reminder_at", "reminder_frequency", "content", "confidence"), createSchedule)
        val updateSchedule = JSONObject(described.single { it.name == "update_schedule" }.arguments)
            .getJSONObject("properties").keys().asSequence().toSet()
        assertEquals(setOf("item_id", "title", "content", "done", "type", "event_id", "remove_from_event",
            "start_date", "start_time", "end_date", "all_day", "clear_due", "recurrence", "scope",
            "reminder_id", "reminder_at", "reminders"), updateSchedule)
        val operations = JSONObject(described.single { it.name == "update_schedule" }.arguments)
            .getJSONObject("properties").getJSONObject("reminders").getJSONObject("items")
        assertFalse(operations.getBoolean("additionalProperties"))
        assertEquals(setOf("action", "reminder_id", "trigger_at", "minutes_before", "label", "recurrence", "scope"),
            operations.getJSONObject("properties").keys().asSequence().toSet())
        val createReminder = JSONObject(described.single { it.name == "create_reminder" }.arguments)
            .getJSONObject("properties").keys().asSequence().toSet()
        assertEquals(setOf("item_id", "trigger_at", "label", "recurrence"), createReminder)
    }

    @Test fun rejectsPathsLinksAndUnexpectedFieldsAndScopesFiles() = runBlocking {
        for (name in listOf("../a", "/etc", ".", "..", "a/b", "a\\b", "-x", "x\u0000")) {
            assertEquals("invalid_arguments", call("write_file", "name" to name, "content" to "a").getString("status"))
        }
        assertEquals("invalid_arguments", call("list_files", "path" to "a").getString("status"))
        assertTrue(prompts.isEmpty())
        call("write_file", "name" to "笔记.txt", "content" to "会议")
        assertEquals("会议", call("read_file", "name" to "笔记.txt").getString("text"))
        allow = false
        assertEquals("declined", call("write_file", "name" to "笔记.txt", "content" to "替换").getString("status"))
        assertEquals("会议", space.file("笔记.txt").readText())
        val another = ChatWorkspace(context, UUID.randomUUID().toString())
        assertTrue(another.files().isEmpty())
        val link = File(space.file("笔记.txt").parentFile, "link")
        java.nio.file.Files.createSymbolicLink(link.toPath(), space.file("笔记.txt").toPath())
        assertEquals("invalid_arguments", call("read_file", "name" to "link").getString("status"))
        space.clear()
        assertFalse(link.exists())
    }

    @Test fun newPackageGoesThroughReviewAndCannotRunBeforeApproval() = runBlocking {
        val result = call("create_tool", "name" to "Text reader", "extension" to "abc", "description" to "Test",
            "source" to "print('hello')")
        assertEquals("pending", result.getString("status"))
        val id = result.getLong("tool_id")
        assertEquals("print('hello')", graph.toolRepository.reviewPending(id).source)
        assertFalse(call("list_tools").toString().contains("print('hello')"))
        assertEquals("unavailable", call("run_tool", "tool_id" to id, "name" to "example.abc").getString("status"))
        assertEquals("invalid_arguments", call("get_tool_info", "tool_id" to 1.5).getString("status"))
        graph.thirdPartyToolPolicy.disable()
        assertFalse(catalog.modelToolsForPrompt().any { it.name == "create_tool" })
        assertEquals(ToolRepository.STATUS_PENDING, graph.toolRepository.get(id)?.status)
    }

    @Test fun declinedFileCannotBeReadThroughAnotherToolInTheSameTurn() = runBlocking {
        space.save("sample.txt", "fixture".byteInputStream())
        allow = false
        assertEquals("declined", call("execute_shell", "command" to "cat sample.txt").getString("status"))
        allow = true
        assertEquals("declined", call("read_file", "name" to "sample.txt").getString("status"))
        assertEquals("declined", call("run_python", "code" to "print(data)", "input_file" to "sample.txt").getString("status"))
        assertEquals(1, prompts.size)
        val next = ToolCatalog.chat(ChatCapabilities(graph, space, policy) { _, _ -> true }.tools(), policy)
        assertEquals("fixture", next.dispatch("read_file", JSONObject().put("name", "sample.txt")).getString("text"))
    }

    @Test fun decliningAPackageBlocksOtherSubmissionRoutes() = runBlocking {
        space.save("package.zip", "fixture".byteInputStream())
        allow = false
        assertEquals("declined", call("import_tool", "name" to "package.zip").getString("status"))
        allow = true
        assertEquals("declined", call("create_tool", "name" to "Reader", "extension" to "abc",
            "description" to "Example", "source" to "print('fixture')").getString("status"))
        assertTrue(graph.toolRepository.listByName("Reader").isEmpty())
        assertEquals(1, prompts.size)
    }

    @Test fun toolDisabledDuringApprovalCannotOpenRuntime() = runBlocking {
        val repo = graph.toolRepository
        val tool = repo.create("Fixture", listOf("abc"), "test", "print('fixture')", builtin = false)
        com.example.qqaihelper.tools.approvePendingToolForTest(repo, tool.id)
        space.save("data.abc", "fixture".byteInputStream())
        beforeApproval = { repo.setStatus(tool.id, ToolRepository.STATUS_STALE) }
        graph.documentRuntimeOpenerForTests = { error("runtime must not be opened") }
        assertEquals("unavailable", call("run_tool", "tool_id" to tool.id, "name" to "data.abc").getString("status"))
        assertEquals(1, prompts.size)
        assertEquals(0, repo.get(tool.id)?.useCount)
    }

    @Test fun pipOnlyAcceptsRequirementsAndCannotRetryAfterDeclineViaTerminal() = runBlocking {
        for (spec in listOf("-r foo", "../local", "x@y", "https://example.org/x", "hello.whl",
            "x;date", "x[extra]", "a --index-url x", "x\nfoo", "pip", "six==1a/2", "abc ABC")) {
            assertEquals(spec, "invalid_arguments", call("install_dependency", "package" to spec).getString("status"))
        }
        assertTrue(prompts.isEmpty())
        allow = false
        val spec = "humanize>=4.0,<5 python_dateutil==2.9.0.post0"
        assertEquals("declined", call("install_dependency", "package" to spec).getString("status"))
        assertTrue(prompts.single().contains("pip install $spec"))
        assertTrue(prompts.single().contains("PyPI"))
        allow = true
        assertEquals("declined", call("execute_shell", "command" to "pip install six").getString("status"))
        assertEquals(1, prompts.size)
    }

    @Test fun pipInstallationRequiresPythonPermissionEvenViaTerminal() = runBlocking {
        policy.setEnabled(ChatCapability.PYTHON, false)
        assertFalse(catalog.modelToolsForPrompt().any { it.name == "install_dependency" })
        suspend fun install() = call("execute_shell", "command" to "python3 -m pip install humanize")
        assertTrue(runCatching { install() }.exceptionOrNull() is AgentPermissionDenied)
        assertTrue(prompts.isEmpty())
        policy.setEnabled(ChatCapability.PYTHON, true)
        beforeApproval = { policy.setEnabled(ChatCapability.PYTHON, false) }
        assertTrue(runCatching { install() }.exceptionOrNull() is AgentPermissionDenied)
        assertEquals(1, prompts.size)
    }

    @Test fun missingPythonRuntimeNeverReportsAnInstall() = runBlocking {
        val pip = PipPackages(context, PackagedPythonRuntime(null, context.filesDir, context.assets::open))
        assertEquals("unavailable", pip.install(PipRequest.parse("humanize")).getString("status"))
        assertTrue(pip.installed().isEmpty())
    }

    @Test fun pipRecoversInterruptedPublicationAndRemovesOnlyItsOwnStagingArea() = runBlocking {
        val root = File(context.noBackupFilesDir, "tool-pip-v1")
        val previous = File(root, "previous")
        assertTrue(File(previous, "packages").mkdirs())
        File(previous, "lock.json").writeText("""{"six":{"version":"1.17.0"}}""")
        val work = File(root, "work").apply { mkdir() }
        val external = File(context.cacheDir, "untouched").apply { mkdir() }
        val data = File(external, "keep").apply { writeText("user") }
        java.nio.file.Files.createSymbolicLink(File(work, "temp").toPath(), external.toPath())
        val packages = graph.pipPackages
        assertEquals(mapOf("six" to "1.17.0"), packages.installed())
        assertFalse(previous.exists())
        assertFalse(work.exists())
        assertEquals("user", data.readText())
        packages.clear()
        assertTrue(packages.installed().isEmpty())
    }

    @Test fun changingOnlyEndDateKeepsStartAndParentInSync() = runBlocking {
        val result = CreateScheduleTool(graph.decisionApplier, graph.clock, "教评").execute(
            JSONObject("""{"title":"教评","start_date":"2099-12-14","end_date":"2099-12-31"}"""))
        val id = result.getLong("item_id")
        val parentId = requireNotNull(graph.items.get(id)?.eventId)
        val start = graph.events.get(parentId)?.startAt
        assertEquals("updated", call("update_schedule", "item_id" to id, "end_date" to "2099-12-30").getString("status"))
        assertEquals(start, graph.events.get(parentId)?.startAt)
        assertEquals(graph.items.get(id)?.due, graph.events.get(parentId)?.endAt)
        assertEquals("2099-12-14 至 2099-12-30", graph.items.get(id)?.dueRaw)
        assertEquals("invalid_arguments", call("update_schedule", "item_id" to id, "end_date" to "2099-12-01").getString("status"))
        assertEquals(1, prompts.size)
    }

    @Test fun scheduleQueryFiltersAndOrdersByTheDisplayedOccurrence() = runBlocking {
        val create = CreateScheduleTool(graph.decisionApplier, graph.clock, "日程")
        val recurringId = create.execute(JSONObject(
            """{"title":"重复检查","start_date":"2099-12-10","start_time":"00:00"}"""
        )).getLong("item_id")
        val nextDate = LocalDate.parse("2099-12-17")
        val next = nextDate.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val recurring = checkNotNull(graph.items.get(recurringId))
        graph.items.update(
            recurring.copy(nextOccurrence = ScheduleTime.iso(next), rrule = "FREQ=DAILY;INTERVAL=7"), graph.clock.now()
        )
        val earlierId = create.execute(JSONObject(
            """{"title":"提前检查","start_date":"2099-12-16","start_time":"12:00"}"""
        )).getLong("item_id")
        val laterId = create.execute(JSONObject(
            """{"title":"普通检查","start_date":"2099-12-17","start_time":"12:00"}"""
        )).getLong("item_id")

        val original = call("query_schedule", "start_date" to "2099-12-10", "end_date" to "2099-12-16").getJSONArray("items")
        assertEquals(1, original.length())
        assertEquals(earlierId, original.getJSONObject(0).getLong("item_id"))

        val matching = call("query_schedule", "start_date" to nextDate.toString(), "end_date" to nextDate.toString())
        val items = matching.getJSONArray("items")
        assertEquals(2, items.length())
        assertEquals(recurringId, items.getJSONObject(0).getLong("item_id"))
        assertEquals("2099-12-17T00:00", items.getJSONObject(0).getString("time"))
        assertEquals(laterId, items.getJSONObject(1).getLong("item_id"))

        val sorted = call("query_schedule").getJSONArray("items")
        assertEquals(listOf(earlierId, recurringId, laterId), (0 until sorted.length()).map {
            sorted.getJSONObject(it).getLong("item_id")
        })
    }

    @Test fun scheduleQueryFindsAllDayWindowWhenItsEndIsOutsideTheSelectedDates() = runBlocking {
        val result = CreateScheduleTool(graph.decisionApplier, graph.clock, "假期").execute(
            JSONObject("""{"title":"假期","start_date":"2099-12-14","end_date":"2099-12-31"}"""))
        val matching = call("query_schedule", "start_date" to "2099-12-17", "end_date" to "2099-12-17")
        val items = matching.getJSONArray("items")
        assertEquals(1, items.length())
        assertEquals(result.getLong("item_id"), items.getJSONObject(0).getLong("item_id"))
        assertEquals("2099-12-14 至 2099-12-31", items.getJSONObject(0).getString("time"))
    }

    @Test fun updateScheduleCanReplaceOnlyTheReminder() = runBlocking {
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
            .grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val itemId = CreateScheduleTool(graph.decisionApplier, graph.clock, "开会").execute(
            JSONObject("""{"title":"开会","start_date":"2099-12-20","start_time":"15:00"}""")
        ).getLong("item_id")
        val db = graph.helper.readableDatabase
        val item = graph.items.get(itemId)
        val old = ReminderStore.list(db, itemId).single()
        val result = call("update_schedule", "item_id" to itemId, "reminder_at" to "2099-12-20T14:30:00+08:00")
        assertEquals("scheduled", result.getString("status"))
        assertEquals("canceled", ReminderStore.get(db, old.id)?.status)
        assertEquals(item, graph.items.get(itemId))
        val updated = ReminderStore.list(db, itemId).single { it.status == "scheduled" }
        assertEquals("2099-12-20T06:30:00.000Z", updated.triggerAt)
        assertEquals(1, prompts.size)
    }

    @Test fun scopedReminderUpdateRejectsAmbiguityAndRetainsTheSelectedRule() = runBlocking {
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
            .grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val itemId = CreateScheduleTool(graph.decisionApplier, graph.clock, "开会").execute(
            JSONObject("""{"title":"开会","start_date":"2099-12-20","start_time":"15:00"}""")
        ).getLong("item_id")
        val db = graph.helper.writableDatabase
        val auto = ReminderStore.list(db, itemId).single()
        val custom = ReminderStore.create(db, itemId, ReminderStore.Spec(
            "2099-12-20T14:50:00.000Z", "材料", "FREQ=DAILY", "14:50"
        ))
        val original = ReminderStore.list(db, itemId)
        suspend fun change(vararg fields: Pair<String, Any>) = call(
            "update_schedule", "item_id" to itemId, "reminder_at" to "2099-12-20T14:30:00Z", *fields
        )
        assertEquals("unavailable", change().getString("status"))
        assertEquals("unavailable", change("reminder_id" to custom + 1).getString("status"))
        assertEquals("invalid_arguments", change("reminder_id" to custom,
            "reminders" to org.json.JSONArray("""[{"action":"cancel","reminder_id":$custom}]""")).getString("status"))
        assertTrue(prompts.isEmpty())
        assertEquals(original, ReminderStore.list(db, itemId))

        val saved = change("reminder_id" to custom)
        assertEquals("scheduled", saved.getString("status"))
        val replacement = requireNotNull(ReminderStore.get(db, saved.getLong("reminder_id")))
        assertEquals("unchanged", change("reminder_id" to replacement.id).getString("status"))
        assertEquals(1, prompts.size)
        assertEquals("材料", replacement.label)
        assertEquals("FREQ=DAILY", replacement.recurrenceRule)
        assertEquals(auto, ReminderStore.get(db, auto.id))
        assertEquals("canceled", ReminderStore.get(db, custom)?.status)
    }

    @Test fun reminderPermissionIsRequiredBeforeAndAfterScheduleUpdateApproval() = runBlocking {
        val id = CreateScheduleTool(graph.decisionApplier, graph.clock, "会议").execute(
            JSONObject("""{"title":"会议","start_date":"2099-12-20","start_time":"15:00"}""")
        ).getLong("item_id")
        val db = graph.helper.readableDatabase
        val original = ReminderStore.list(db, id)
        suspend fun change() = call("update_schedule", "item_id" to id, "reminder_at" to "2099-12-20T14:30:00Z")
        policy.setEnabled(ChatCapability.REMINDERS, false)
        assertTrue(runCatching { change() }.exceptionOrNull() is AgentPermissionDenied)
        assertTrue(prompts.isEmpty())
        policy.setEnabled(ChatCapability.REMINDERS, true)
        beforeApproval = { policy.setEnabled(ChatCapability.REMINDERS, false) }
        assertTrue(runCatching { change() }.exceptionOrNull() is AgentPermissionDenied)
        policy.setEnabled(ChatCapability.REMINDERS, true)
        beforeApproval = {}
        allow = false
        assertEquals("declined", change().getString("status"))
        assertEquals(original, ReminderStore.list(db, id))
    }

    @Test fun confirmedChangesHaveFreshnessChecksAndSoftDelete() = runBlocking {
        val result = CreateScheduleTool(graph.decisionApplier, graph.clock, "开会").execute(
            JSONObject("""{"title":"开会","start_date":"2099-12-20","start_time":"17:00"}"""))
        val id = result.getLong("item_id")
        assertEquals(1, call("query_schedule", "keyword" to "开会").getJSONArray("items").length())
        allow = false
        assertEquals("declined", call("delete_schedule", "item_id" to id).getString("status"))
        assertNull(graph.items.get(id)?.deletedAt)
        allow = true
        beforeApproval = { graph.items.setDone(id, true, graph.clock.now()) }
        assertEquals("changed", call("update_schedule", "item_id" to id, "title" to "修改").getString("status"))
        assertEquals("开会", graph.items.get(id)?.title)
        beforeApproval = {}
        assertEquals("updated", call("update_schedule", "item_id" to id, "title" to "月会").getString("status"))
        assertEquals("月会", graph.items.get(id)?.title)
        // The rejected action cannot be retried in this turn, even with a fresh call ID.
        assertEquals("declined", call("delete_schedule", "item_id" to id).getString("status"))
        val next = ToolCatalog.chat(ChatCapabilities(graph, space, policy) { _, _ -> true }.tools(), policy)
        assertEquals("deleted", next.dispatch("delete_schedule", JSONObject().put("item_id", id)).getString("status"))
        assertNotNull(graph.items.get(id)?.deletedAt)
        assertEquals(0, call("query_schedule", "keyword" to "月会").getJSONArray("items").length())
    }

    @Test fun reminderUpdateChecksNotificationAccessAndReplacesOnlyTheSelectedAlarm() = runBlocking {
        val app = org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
        val itemId = CreateScheduleTool(graph.decisionApplier, graph.clock, "复诊").execute(
            JSONObject("""{"title":"复诊","start_date":"2099-12-20","start_time":"17:00"}""")
        ).getLong("item_id")
        val original = graph.items.get(itemId)
        val db = graph.helper.readableDatabase
        val auto = ReminderStore.list(db, itemId).single()
        val newTime = "2099-12-19T09:00:00Z"
        suspend fun replace() = call("update_reminder", "reminder_id" to auto.id, "trigger_at" to newTime)
        app.denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        assertEquals("permission_denied", replace().getString("status"))
        assertEquals(listOf(auto), ReminderStore.list(db, itemId))
        app.grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val updated = replace()
        assertEquals("scheduled", updated.getString("status"))
        assertTrue(updated.getString("precision") in setOf("exact", "inexact"))
        val replacement = requireNotNull(ReminderStore.get(db, updated.getLong("reminder_id")))
        assertTrue(replacement.explicit)
        assertEquals("scheduled", replacement.status)
        assertEquals("canceled", ReminderStore.get(db, auto.id)?.status)
        assertEquals(original, graph.items.get(itemId))
        beforeApproval = { ReminderStore.cancel(graph.helper.writableDatabase, replacement.id) }
        val stale = call("update_reminder", "reminder_id" to replacement.id, "trigger_at" to "2099-12-20T12:00:00Z")
        assertEquals("unchanged", stale.getString("status"))
        assertTrue(ReminderStore.list(db, itemId).all { it.status == "canceled" })
    }

    @Test fun remindersRequireApprovalAndLivePermissionAndReturnPersistedState() = runBlocking {
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
            .grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val itemId = CreateScheduleTool(graph.decisionApplier, graph.clock, "复诊").execute(
            JSONObject("""{"title":"复诊","start_date":"2099-12-20","start_time":"17:00"}""")
        ).getLong("item_id")
        val oneTime = "2099-12-19T09:00:00Z"
        val recurring = "2099-12-20T10:15:00Z"
        val initialReminders = ReminderStore.list(graph.helper.readableDatabase, itemId)
        assertTrue(initialReminders.isNotEmpty())
        assertTrue(initialReminders.none { it.explicit })

        allow = false
        assertEquals(
            "declined",
            call("create_reminder", "item_id" to itemId, "trigger_at" to oneTime).getString("status"),
        )
        assertEquals(initialReminders, ReminderStore.list(graph.helper.readableDatabase, itemId))

        allow = true
        val nextTurn = ToolCatalog.chat(ChatCapabilities(graph, space, policy) { _, summary ->
            prompts.add(summary)
            beforeApproval()
            allow
        }.tools(), policy)
        val first = nextTurn.dispatch("create_reminder", JSONObject()
            .put("item_id", itemId).put("trigger_at", oneTime))
        assertEquals(first.toString(), "scheduled", first.getString("status"))
        assertTrue(first.has("reminder_id"))
        assertEquals(ScheduleTime.iso(java.time.Instant.parse(oneTime).toEpochMilli()), first.getString("trigger_at"))

        val recurringResult = nextTurn.dispatch("create_reminder", JSONObject()
            .put("item_id", itemId).put("trigger_at", recurring)
            .put("recurrence", "FREQ=MONTHLY;BYMONTHDAY=20"))
        assertEquals("scheduled", recurringResult.getString("status"))
        val rows = ReminderStore.list(graph.helper.readableDatabase, itemId)
            .filter { it.status == "scheduled" }
        val explicitRows = rows.filter { it.explicit }
        assertEquals(2, explicitRows.size)
        assertEquals("FREQ=MONTHLY;BYMONTHDAY=20", explicitRows.single { it.recurrenceRule != null }.recurrenceRule)
        assertTrue(explicitRows.single { it.recurrenceRule != null }.localTime!!.isNotBlank())

        val reminderId = first.getLong("reminder_id")
        beforeApproval = { policy.setEnabled(ChatCapability.REMINDERS, false) }
        val permissionFailure = runCatching {
            nextTurn.dispatch("cancel_reminder", JSONObject().put("reminder_id", reminderId))
        }.exceptionOrNull()
        assertTrue(permissionFailure is AgentPermissionDenied)
        assertEquals("scheduled", ReminderStore.list(graph.helper.readableDatabase, itemId)
            .single { it.id == reminderId }.status)

        policy.setEnabled(ChatCapability.REMINDERS, true)
        beforeApproval = {}
        val canceled = nextTurn.dispatch("cancel_reminder", JSONObject().put("reminder_id", reminderId))
        assertEquals("canceled", canceled.getString("status"))
        assertEquals("canceled", ReminderStore.list(graph.helper.readableDatabase, itemId)
            .single { it.id == reminderId }.status)
        val listed = nextTurn.dispatch("list_reminders", JSONObject().put("item_id", itemId))
        assertEquals(3, listed.getJSONArray("reminders").length())
        assertTrue(prompts.any { it.contains("复诊") && it.contains("2099") })
    }
}
