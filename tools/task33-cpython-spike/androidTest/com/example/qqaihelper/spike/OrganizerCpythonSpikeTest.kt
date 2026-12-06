package com.example.qqaihelper.spike

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.qqaihelper.agent.ChangeTransactionStore
import com.example.qqaihelper.agent.PythonCreateEventTool
import com.example.qqaihelper.agent.TermuxPythonRunner
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.ui.OrganizeController
import com.example.qqaihelper.ui.OrganizeUndoVault
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrganizerCpythonSpikeTest {
    @Test fun realPythonProposalCanBeDiscardedAppliedAndUndone() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        ScheduleDbHelper(context).use { it.writableDatabase }
        val root = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "organizer-spike-").toFile()
        val graph = AppGraph(context)
        try {
            val nativeDir = File(context.applicationInfo.nativeLibraryDir)
            val executable = nativeDir.resolve("libtask33_python_spike.so")
            assertTrue(executable.canExecute())
            val home = root.resolve("home")
            val stdlib = home.resolve("lib/python314.zip")
            check(stdlib.parentFile!!.mkdirs())
            val script = root.resolve("organize_create_event.py")
            for ((asset, destination) in listOf(
                "task33-python314.zip" to stdlib, "tools/${script.name}" to script
            )) {
                context.assets.open(asset).use { input -> destination.outputStream().use { input.copyTo(it) } }
            }
            val modules = home.resolve("lib/python3.14/lib-dynload")
            check(modules.mkdirs())
            for (name in listOf("zlib", "unicodedata")) {
                val installed = nativeDir.resolve("libtask33_${name}_spike.so")
                if (installed.isFile) Files.createSymbolicLink(modules.resolve("$name.so").toPath(), installed.toPath())
            }
            val title = "\u5468\u4f1a \"review\""
            var toolCall = JSONObject().put("tool", "create_event")
                .put("args", JSONObject().put("title", " $title ")).toString()
            val finalReply = """{"final":"preview-ready"}"""
            var stagedItemId: Long? = null
            val model = object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                    val observations = JSONObject(user).getJSONArray("observations")
                    if (observations.length() == 0) return toolCall
                    val itemId = stagedItemId ?: return finalReply
                    if (observations.length() != 1) return finalReply
                    val ref = observations.getJSONObject(0).getJSONObject("result").getString("event_ref")
                    return JSONObject().put("tool", "attach_item").put("args",
                        JSONObject().put("item_id", itemId).put("event_ref", ref)).toString()
                }
            }
            val runner = TermuxPythonRunner(executable, home, stdlib, script)
            val requests = mutableListOf<JSONObject>()
            val trackingRunner = object : com.example.qqaihelper.agent.PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): com.example.qqaihelper.agent.PythonResult {
                    requests.add(JSONObject(argv.last()))
                    return runner.run(argv, timeoutMs)
                }
            }
            val flow = OrganizeController(graph, model, OrganizeUndoVault(root.resolve("undo")),
                PythonCreateEventTool(script, trackingRunner))

            val cancelled = flow.propose("Propose an event to discard")
            assertTrue(cancelled.changes.single().description.contains(title))
            assertTrue(graph.events.listWithSummary().isEmpty())
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.cancel(cancelled))
            assertTrue(graph.events.listWithSummary().isEmpty())

            val confirmed = flow.propose("Propose an event to confirm")
            assertTrue(confirmed.changes.single().description.contains(title))
            assertTrue(graph.events.listWithSummary().isEmpty())
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(confirmed).status)
            val event = graph.events.listWithSummary().single()
            assertEquals(title, event.title)

            val renamedTitle = "$title updated"
            toolCall = JSONObject().put("tool", "rename_event").put("args",
                JSONObject().put("event_id", event.id).put("title", " $renamedTitle ")).toString()
            val renamed = flow.propose("Propose a rename")
            assertEquals(3, requests.size)
            assertEquals(event.id, requests.last().getLong("event_id"))
            assertTrue(renamed.changes.single().description.contains(renamedTitle))
            assertEquals(title, graph.events.listWithSummary().single().title)
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(renamed).status)
            assertEquals(renamedTitle, graph.events.listWithSummary().single().title)
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(renamed.id).status)
            assertEquals(title, graph.events.listWithSummary().single().title)

            val itemId = graph.helper.writableDatabase.compileStatement(
                "INSERT INTO item(title,type,due,created_at) VALUES('Follow up','memo'," +
                    "'2099-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')"
            ).use { it.executeInsert() }
            fun itemEvent() = checkNotNull(graph.items.get(itemId)).eventId
            toolCall = JSONObject().put("tool", "attach_item").put("args",
                JSONObject().put("item_id", itemId).put("event_id", event.id)).toString()
            val attached = flow.propose("Propose attaching the memo")
            assertEquals(4, requests.size)
            assertEquals(itemId, requests.last().getLong("item_id"))
            assertEquals(event.id, requests.last().getLong("event_id"))
            assertEquals(null, itemEvent())
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(attached).status)
            assertEquals(event.id, itemEvent())

            toolCall = JSONObject().put("tool", "detach_item").put("args",
                JSONObject().put("item_id", itemId)).toString()
            val detached = flow.propose("Propose detaching the memo")
            assertEquals(5, requests.size)
            assertEquals(1, requests.last().length())
            assertEquals(itemId, requests.last().getLong("item_id"))
            assertEquals(event.id, itemEvent())
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(detached).status)
            assertEquals(null, itemEvent())
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(detached.id).status)
            assertEquals(event.id, itemEvent())
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(attached.id).status)
            assertEquals(null, itemEvent())

            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(confirmed.id).status)
            assertTrue(graph.events.listWithSummary().isEmpty())

            val stagedTitle = "New event for the memo"
            toolCall = JSONObject().put("tool", "create_event").put("args",
                JSONObject().put("title", stagedTitle)).toString()
            stagedItemId = itemId
            val grouped = flow.propose("Create the event and attach the memo")
            assertEquals(7, requests.size)
            val stagedRef = requests.last().getString("event_ref")
            assertTrue(stagedRef.startsWith("${grouped.id}:"))
            assertEquals(itemId, requests.last().getLong("item_id"))
            assertEquals(2, grouped.changes.size)
            assertEquals(null, itemEvent())
            assertTrue(graph.events.listWithSummary().isEmpty())

            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(grouped).status)
            val newEvent = graph.events.listWithSummary().single()
            assertEquals(stagedTitle, newEvent.title)
            assertEquals(newEvent.id, itemEvent())
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(grouped.id).status)
            assertEquals(null, itemEvent())
            assertTrue(graph.events.listWithSummary().isEmpty())

            stagedItemId = null
            val db = graph.helper.writableDatabase
            val sourceEvents = listOf("Interview", "Application").map { sourceTitle ->
                db.compileStatement("INSERT INTO event(title,created_at) VALUES(?,'2026-01-01T00:00:00.000Z')").use {
                    it.bindString(1, sourceTitle)
                    it.executeInsert()
                }
            }
            db.execSQL("UPDATE item SET event_id=? WHERE id=?", arrayOf(sourceEvents.first(), itemId))
            db.execSQL("INSERT INTO item(event_id,title,type,due,created_at) " +
                "VALUES(?,'Second memo','memo','2099-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')",
                arrayOf(sourceEvents.last()))
            val now = graph.clock.now()
            fun membership() = graph.items.queryEffective(now).associate { it.id to it.eventId }
            val originalMembership = membership()
            toolCall = """{"tool":"merge_events","args":{"ids":[${sourceEvents.joinToString(",")}],"title":"Job search"}}"""
            val merge = flow.propose("Merge events")
            assertEquals(8, requests.size)
            val mergeRequest = requests.last()
            assertEquals("merge_events", mergeRequest.getString("kind"))
            val mergeIds = mergeRequest.getJSONArray("ids")
            assertEquals(sourceEvents, (0 until mergeIds.length()).map { mergeIds.getLong(it) })
            assertEquals(originalMembership, membership())
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(merge).status)
            val merged = graph.events.listWithSummary().single { it.status == "active" }
            val mergedMembership = membership()
            assertEquals(originalMembership.keys.associateWith { merged.id }, mergedMembership)

            toolCall = """{"tool":"split_event","args":{"event_id":${merged.id}}}"""
            val split = flow.propose("Restore the original events")
            assertEquals(9, requests.size)
            assertEquals(1, requests.last().length())
            assertEquals(merged.id, requests.last().getLong("event_id"))
            assertTrue(split.changes.single().description.contains("Interview"))
            assertEquals(mergedMembership, membership())
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(split).status)
            assertEquals(originalMembership, membership())
            assertEquals("archived", graph.events.get(merged.id)?.status)
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(split.id).status)
            assertEquals(mergedMembership, membership())
            assertEquals("active", graph.events.get(merged.id)?.status)

            val deleteIds = mergedMembership.keys.sortedDescending()
            assertEquals(2, deleteIds.size)
            toolCall = """{"tool":"delete_items","args":{"ids":[${deleteIds.joinToString(",")}]}}"""
            val discardDelete = flow.propose("Preview deletion without applying it")
            assertEquals(2, discardDelete.changes.size)
            assertEquals(mergedMembership, membership())
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.cancel(discardDelete))
            assertEquals(mergedMembership, membership())

            val delete = flow.propose("Delete both memos")
            assertEquals(11, requests.size)
            for (request in requests.takeLast(2)) {
                assertEquals(1, request.length())
                val ids = request.getJSONArray("ids")
                assertEquals(deleteIds, (0 until ids.length()).map { ids.getLong(it) })
            }
            assertEquals(2, delete.changes.size)
            assertEquals(mergedMembership, membership())
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(delete).status)
            assertTrue(membership().isEmpty())
            assertTrue(deleteIds.all { checkNotNull(graph.items.get(it)).deletedAt != null })
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(delete.id).status)
            assertTrue(deleteIds.all { checkNotNull(graph.items.get(it)).deletedAt == null })
            assertEquals(mergedMembership, membership())

            toolCall = """{"tool":"merge_items","args":{"ids":[${deleteIds.joinToString(",")}],"title":"Combined memos"}}"""
            val mergeMemos = flow.propose("Combine both memos")
            assertEquals(12, requests.size)
            val memoRequest = requests.last()
            assertEquals("merge_items", memoRequest.getString("kind"))
            assertEquals("Combined memos", memoRequest.getString("title"))
            val memoIds = memoRequest.getJSONArray("ids")
            val orderedIds = deleteIds.sorted()
            assertEquals(orderedIds, (0 until memoIds.length()).map { memoIds.getLong(it) })
            assertEquals(mergedMembership, membership())
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(mergeMemos).status)
            val combined = graph.items.queryEffective(now).single()
            assertEquals("Combined memos", combined.title)
            val sourceIds = JSONObject(checkNotNull(combined.sourceItems)).getJSONArray("source_ids")
            assertEquals(orderedIds, (0 until sourceIds.length()).map { sourceIds.getLong(it) })
            assertEquals(listOf("Follow up", "Second memo"), orderedIds.map { graph.items.get(it)?.title })
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(mergeMemos.id).status)
            assertEquals(mergedMembership, membership())

            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(merge.id).status)
            assertEquals(originalMembership, membership())
            assertEquals(sourceEvents.toSet(), graph.events.listWithSummary().filter { it.status == "active" }.map { it.id }.toSet())
            assertTrue(graph.events.get(merged.id) == null)
        } finally {
            graph.close()
            context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
            check(root.deleteRecursively())
        }
    }
}
