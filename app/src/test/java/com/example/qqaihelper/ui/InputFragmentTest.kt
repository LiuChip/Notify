package com.example.qqaihelper.ui

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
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
            repeat(2) { index ->
                val tool = graph.toolRepository.create("Reader $index", listOf("docx"), "Read", "source", false)
                graph.toolRepository.setStatus(tool.id, com.example.qqaihelper.tools.ToolRepository.STATUS_NORMAL)
            }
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
            shadowOf(Looper.getMainLooper()).idle()

            val message = activity.findViewById<TextView>(R.id.analysisResult).text.toString()
            assertEquals(activity.getString(R.string.document_tool_ambiguous, "docx"), message)
            assertNotEquals(activity.getString(R.string.docx_open_failed), message)
        }
    }

    @Test fun unavailableDocumentToolShowsImportAndAgentLearningAction() {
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
            shadowOf(Looper.getMainLooper()).idle()

            val message = activity.findViewById<TextView>(R.id.analysisResult).text.toString()
            assertEquals(activity.getString(R.string.document_tool_unavailable, "pdf"), message)
            assertNotEquals(activity.getString(R.string.docx_open_failed), message)
            assertNull(ShadowDialog.getLatestDialog())
        }
    }
}
