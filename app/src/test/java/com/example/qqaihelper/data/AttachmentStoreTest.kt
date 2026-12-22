package com.example.qqaihelper.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AttachmentStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = AttachmentStore(context)
    private val uri = Uri.parse("content://document-samples/mock")
    private val root = context.filesDir.resolve("attachments")

    @Test fun failedReadsAndOversizedStreamsNeverLeavePrivateFiles() {
        val local = context.filesDir.resolve("private.txt").apply { writeText("sample") }
        assertTrue(runCatching { store.importUri(Uri.fromFile(local)) }.isFailure)
        assertFalse(store.delete("../private.txt"))
        assertTrue(local.exists())
        shadowOf(context.contentResolver).registerInputStream(uri, "too many".byteInputStream())
        assertTrue(runCatching { store.importUri(uri, 3) }.isFailure)
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    @Test fun importRespectsTotalAppBudgetBeforeWritingPastIt() {
        val baseline = StorageUsage.measure(context).appBytes
        val limit = baseline + 3
        shadowOf(context.contentResolver).registerInputStream(uri, "four".byteInputStream())
        assertTrue(runCatching { store.importUri(uri, maxBytes = 8, appLimitBytes = limit) }.isFailure)
        assertTrue(StorageUsage.measure(context).appBytes <= limit)
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    @Test fun corruptImageAndExpiredGrantFailWithoutKeepingAPartialCopy() {
        ShadowContentResolver.registerProviderInternal(uri.authority!!, object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "image/png"
            override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? {
                if (uri.lastPathSegment == "expired") throw SecurityException("permission denied")
                return null
            }
            override fun insert(uri: Uri, values: ContentValues?) = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
        })
        shadowOf(context.contentResolver).registerInputStream(uri, "bad".byteInputStream())
        assertTrue(runCatching { store.importUri(uri) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { store.importUri(Uri.withAppendedPath(uri, "expired")) }.exceptionOrNull() is SecurityException)
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }
}
