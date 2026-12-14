package com.example.qqaihelper.ui

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.tools.ToolRepository
import com.example.qqaihelper.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowDialog
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en")
class InputFragmentTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(com.example.qqaihelper.data.ScheduleDbHelper.DATABASE_NAME)
    }

    @After fun tearDown() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(com.example.qqaihelper.data.ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun ambiguousDocumentToolsShowAnActionableErrorInsteadOfCrashing() {
        Robolectric.buildActivity(HomeActivity::class.java).setup().use { host ->
            val activity = host.get()
            val graph = HomeActivity.graphFor(activity)
            graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
            graph.toolRepository.listByLru().filter { it.builtin && "docx" in it.extensions && it.status == ToolRepository.STATUS_NORMAL }
                .forEach { graph.toolRepository.setStatus(it.id, ToolRepository.STATUS_STALE) }
            val first = graph.toolRepository.create("Reader 0", listOf("docx"), "Read", "source", false)
            graph.helper.writableDatabase.execSQL(
                "UPDATE tool SET status=? WHERE id=?", arrayOf(ToolRepository.STATUS_NORMAL, first.id),
            )
            val legacyDuplicate = graph.toolRepository.create("Reader 1", listOf("docx"), "Read", "source", false)
            graph.helper.writableDatabase.execSQL(
                "UPDATE tool SET status=?, approved_by=?, approved_at=? WHERE id=?",
                arrayOf(ToolRepository.STATUS_NORMAL, "legacy-test", "2026-12-14T10:00:00Z", legacyDuplicate.id),
            )
            activity.findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.bottomNav)
                .selectedItemId = R.id.input
            activity.supportFragmentManager.executePendingTransactions()
            activity.findViewById<android.view.View>(R.id.pickDocxButton).performClick()
            val request = requireNotNull(shadowOf(activity).nextStartedActivityForResult)
            ShadowContentResolver.registerProviderInternal("documents", object : ContentProvider() {
                override fun onCreate() = true
                override fun getType(uri: Uri) = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? = null
                override fun insert(uri: Uri, values: ContentValues?) = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
            })
            activity.activityResultRegistry.dispatchResult(
                request.requestCode, Activity.RESULT_OK, Intent().setData(Uri.parse("content://documents/duplicate")),
            )
            // MIME lookup runs on Dispatchers.IO before the fragment posts its result.
            val result = activity.findViewById<TextView>(R.id.analysisResult)
            val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3)
            while (result.text.isEmpty() && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                if (result.text.isEmpty()) Thread.sleep(10)
            }
            val message = result.text.toString()
            assertEquals(activity.getString(R.string.document_tool_ambiguous, "docx"), message)
            assertNotEquals(activity.getString(R.string.docx_open_failed), message)
        }
    }

    @Test fun unknownDocumentLearningSendsOnlyExtensionAndDescriptionAndStaysPending() {
        val graph = HomeActivity.graphFor(context)
        graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
        var modelPrompt = ""
        var modelCalls = 0
        graph.toolLearningLlmClientForTests = object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                modelCalls++
                modelPrompt = user
                return """{"name":"Course reader","extensions":["course"],"description":"Read course schedule","source":"# safe parser proposal"}"""
            }
        }
        var contentOpened = false
        ShadowContentResolver.registerProviderInternal("learning-documents", object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "application/x-course-export"
            override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor =
                MatrixCursor(arrayOf("_display_name")).apply { addRow(arrayOf("weekly.COURSE")) }
            override fun openFile(uri: Uri, mode: String): android.os.ParcelFileDescriptor? {
                contentOpened = true
                throw IllegalStateException("learning must not read document bytes")
            }
            override fun insert(uri: Uri, values: ContentValues?) = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
        })

        Robolectric.buildActivity(HomeActivity::class.java).setup().use { host ->
            val activity = host.get()
            activity.findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.bottomNav)
                .selectedItemId = R.id.input
            activity.supportFragmentManager.executePendingTransactions()
            activity.findViewById<android.view.View>(R.id.learnDocumentFormatButton).performClick()
            val request = requireNotNull(shadowOf(activity).nextStartedActivityForResult)
            activity.activityResultRegistry.dispatchResult(
                request.requestCode, Activity.RESULT_OK, Intent().setData(Uri.parse("content://learning-documents/course")),
            )
            val dialogDeadline = System.currentTimeMillis() + 3_000
            var pendingDialog = ShadowDialog.getLatestDialog()
            while (pendingDialog == null && System.currentTimeMillis() < dialogDeadline) {
                Thread.sleep(25)
                shadowOf(Looper.getMainLooper()).idle()
                pendingDialog = ShadowDialog.getLatestDialog()
            }
            val dialog = pendingDialog as androidx.appcompat.app.AlertDialog
            val edit = (dialog.window!!.decorView as android.view.ViewGroup).let { root ->
                val all = java.util.ArrayList<android.widget.EditText>()
                fun collect(view: android.view.View) {
                    if (view is android.widget.EditText) all += view
                    if (view is android.view.ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i))
                }
                collect(root)
                all.single()
            }
            edit.setText("weekly timetable with courses and rooms")
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).performClick()
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline && graph.toolRepository.listByName("Course reader").isEmpty()) {
                Thread.sleep(20)
                shadowOf(Looper.getMainLooper()).idle()
            }

            val proposal = graph.toolRepository.listByName("Course reader").single()
            assertEquals(ToolRepository.STATUS_PENDING, proposal.status)
            assertEquals("{\"extension\":\"course\",\"brief_description\":\"weekly timetable with courses and rooms\"}", modelPrompt)
            assertEquals(1, modelCalls)
            assertTrue(!contentOpened)
            assertEquals("# safe parser proposal", java.io.File(proposal.scriptPath).readText())


        }
    }

    @Test fun packagedPdfDoesNotFallBackToAgentLearning() {
        Robolectric.buildActivity(HomeActivity::class.java).setup().use { host ->
            val activity = host.get()
            activity.findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.bottomNav)
                .selectedItemId = R.id.input
            activity.supportFragmentManager.executePendingTransactions()
            activity.findViewById<android.view.View>(R.id.pickDocxButton).performClick()
            val request = requireNotNull(shadowOf(activity).nextStartedActivityForResult)
            ShadowContentResolver.registerProviderInternal("documents", object : ContentProvider() {
                override fun onCreate() = true
                override fun getType(uri: Uri) = "application/pdf"
                override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? = null
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
            })
            val uri = Uri.parse("content://documents/missing-tool")

            activity.activityResultRegistry.dispatchResult(
                request.requestCode, Activity.RESULT_OK, Intent().setData(uri),
            )
            shadowOf(Looper.getMainLooper()).idleFor(2, java.util.concurrent.TimeUnit.SECONDS)

            val message = activity.findViewById<TextView>(R.id.analysisResult).text.toString()
            // PDF is now a packaged format; a missing native runtime must not fall through to learning.
            assertTrue(message.isEmpty() || message == activity.getString(R.string.docx_runtime_unavailable))
            assertNotEquals(activity.getString(R.string.document_tool_unavailable, "pdf"), message)
            assertNull(ShadowDialog.getLatestDialog())
        }
    }
}
