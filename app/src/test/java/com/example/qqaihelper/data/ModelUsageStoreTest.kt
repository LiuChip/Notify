package com.example.qqaihelper.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelUsageStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val databaseName = "model-usage-test.db"
    private lateinit var helper: ScheduleDbHelper
    private lateinit var store: ModelUsageStore

    @Before fun setUp() {
        context.deleteDatabase(databaseName)
        helper = ScheduleDbHelper(context, databaseName)
        helper.writableDatabase
        store = ModelUsageStore(helper)
    }

    @After fun tearDown() {
        helper.close()
        context.deleteDatabase(databaseName)
    }

    @Test fun groupsUnfilteredResultsByModelPurposeAndProviderAndKeepsMissingTokensUnknown() {
        val now = 1_800_000_000_000L
        store.record("model-a", "chat", "cloud", success = true, now = now,
            promptTokens = 12, completionTokens = 8, totalTokens = 20)
        store.record("model-a", "chat", "cloud", success = false, now = now + 1)
        store.record("model-a", "chat", "local", success = true, now = now + 2,
            promptTokens = 40, completionTokens = 10, totalTokens = 50)
        store.record("model-b", "analysis", "cloud", success = true, now = now + 3)

        val summaries = store.summaries()
        assertEquals(3, summaries.size)
        val cloudChat = summaries.single { it.model == "model-a" && it.provider == "cloud" }
        assertEquals("chat", cloudChat.purpose)
        assertEquals(2, cloudChat.calls)
        assertEquals(1, cloudChat.successes)
        assertEquals(1, cloudChat.failures)
        assertEquals(20L, cloudChat.totalTokens)
        assertEquals(1, cloudChat.tokenReportedCalls)
        val localChat = summaries.single { it.provider == "local" }
        assertEquals(50L, localChat.totalTokens)
        val unknown = summaries.single { it.model == "model-b" }
        assertNull(unknown.totalTokens)
        assertEquals(0, unknown.tokenReportedCalls)
    }

    @Test fun filtersByTimeModelAndPurposeAndCanClearAllRecords() {
        val day = 1_800_000_000_000L
        store.record("model-a", "chat", "cloud", true, day)
        store.record("model-a", "chat", "cloud", true, day + DAY_MS)
        store.record("model-b", "analysis", "local", false, day + DAY_MS)

        val filtered = store.summaries(from = day + DAY_MS, until = day + 2 * DAY_MS,
            model = "model-a", purpose = "chat")
        assertEquals(1, filtered.size)
        assertEquals(1, filtered.single().calls)
        assertEquals(listOf("model-a", "model-b"), store.filters().models)
        assertEquals(listOf("analysis", "chat"), store.filters().purposes)

        store.clear()
        assertEquals(emptyList<ModelUsageStore.Summary>(), store.summaries())
        assertEquals(ModelUsageStore.Filters(emptyList(), emptyList()), store.filters())
    }

    @Test fun oldRowsArePrunedWhenNewUsageIsRecorded() {
        val now = 1_800_000_000_000L
        store.record("old", "chat", "cloud", true, now - 91L * DAY_MS)
        store.record("new", "chat", "cloud", true, now)
        assertEquals(listOf("new"), store.summaries().map { it.model })
    }

    @Test fun separateCounterCoverageDoesNotInventAMissingTotal() {
        val now = 1_800_000_000_000L
        store.record("m", "analysis", "cloud", true, now, promptTokens = 12, completionTokens = 3)
        store.record("m", "analysis", "cloud", false, now, promptTokens = 7, completionTokens = -1,
            totalTokens = Long.MAX_VALUE)
        val summary = store.summaries().single()
        assertEquals(19L, summary.promptTokens)
        assertEquals(2, summary.promptReportedCalls)
        assertEquals(3L, summary.completionTokens)
        assertEquals(1, summary.completionReportedCalls)
        assertNull(summary.totalTokens)
        assertEquals(0, summary.tokenReportedCalls)
    }

    @Test fun cleanupBoundsTheNumberOfCallsAndExpiresRowsWithoutANewRequest() {
        val now = 1_800_000_000_000L
        store.record("oldest", "chat", "cloud", true, now)
        helper.writableDatabase.execSQL("""
            WITH RECURSIVE calls(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM calls WHERE n<1999)
            INSERT INTO model_usage(model,purpose,provider,success,created_at)
            SELECT 'batch','chat','cloud',1,? FROM calls
        """.trimIndent(), arrayOf(ScheduleTime.iso(now)))
        store.record("newest", "chat", "cloud", false, now + 1)
        assertEquals(2_000, store.summaries().sumOf { it.calls })
        assertEquals(listOf("batch", "newest"), store.filters().models)
        store.cleanup(now + 90L * DAY_MS + 1)
        assertEquals(listOf("newest"), store.filters().models)
        store.cleanup(now + 90L * DAY_MS + 2)
        assertEquals(emptyList<ModelUsageStore.Summary>(), store.summaries())
    }

    private companion object { const val DAY_MS = 86_400_000L }
}
