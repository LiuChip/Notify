package com.example.qqaihelper.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProfileRepositoryTest {
    private val now = 1_800_000_000_000L
    private val databaseName = "profile-test-${UUID.randomUUID()}.db"
    private lateinit var context: Context
    private lateinit var helper: ScheduleDbHelper
    private lateinit var profiles: ProfileRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        helper = ScheduleDbHelper(context, databaseName)
        profiles = ProfileRepository(helper)
    }

    @After
    fun tearDown() {
        helper.close()
        context.deleteDatabase(databaseName)
    }

    @Test
    fun captureMigrationMarkerIsNotAnEditableProfileFact() {
        CaptureRuleRepository(context, helper).migrateLegacyIfNeeded()
        val markerId = helper.readableDatabase.rawQuery(
            "SELECT id FROM profile WHERE source = ?", arrayOf("internal:capture-rule-migration-v1")
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getLong(0)
        }
        assertTrue(profiles.listForManagement(now).isEmpty())
        assertFalse(profiles.confirm(markerId, now))
        assertNull(profiles.upsertUserFact(markerId, "Changed", 1.0, null, null, now))
        assertFalse(profiles.delete(markerId))
        assertTrue(profiles.queryTop(30, now).isEmpty())
    }

    @Test
    fun agentProposalSurvivesReopenButIsNotInjectedUntilConfirmed() {
        val id = profiles.propose("课程=软件工程", 0.75, "文件推断", now + 100, now)
        profiles.markUsed(id, now + 1)

        helper.close()
        helper = ScheduleDbHelper(context, databaseName)
        profiles = ProfileRepository(helper)
        assertEquals(emptyList<ProfileFact>(), profiles.listTopN(now, 30))
        val pending = profiles.listForManagement(now).single()
        assertEquals(id, pending.id)
        assertEquals("课程=软件工程", pending.fact)
        assertEquals(0.75, pending.confidence, 0.0)
        assertEquals("文件推断", pending.source)
        assertEquals(now + 100, pending.expiresAt)
        assertEquals("pending", pending.status)
        assertNull(pending.lastUsed)
        assertEquals(0L, pending.useCount)

        assertTrue(profiles.confirm(id, now))
        assertFalse(profiles.confirm(id, now))
        assertEquals(listOf(ProfileFact(id, "课程=软件工程", 0.75)), profiles.queryTop(30, now))
    }

    @Test
    fun userEditPreservesIdentityAndUsageAndDeleteImmediatelyRemovesFact() {
        val id = checkNotNull(profiles.upsertUserFact(null, "课程=计组", 1.0, "用户明确告知", now + 10, now))
        profiles.markUsed(id, now + 1)

        assertEquals(id, profiles.upsertUserFact(id, "课程=数据库", 0.9, null, null, now + 5))
        assertEquals(listOf(ProfileFact(id, "课程=数据库", 0.9)), profiles.queryTop(30, now + 20))
        val entry = profiles.listForManagement(now + 20).single()
        assertEquals(now, entry.createdAt)
        assertEquals(now + 1, entry.lastUsed)
        assertEquals(1L, entry.useCount)
        assertNull(entry.source)
        assertNull(entry.expiresAt)

        assertTrue(profiles.delete(id))
        assertFalse(profiles.delete(id))
        assertNull(profiles.upsertUserFact(id, "不应重新创建", 1.0, null, null, now + 21))
        assertTrue(profiles.queryTop(30, now + 21).isEmpty())
        assertTrue(profiles.listForManagement(now + 21).isEmpty())
    }

    @Test
    fun expiryBoundaryUsesStrictLessThanAndExpiredEntriesArePersistedForReview() {
        val expired = profiles.insert("上学期课程", 0.95, "用户明确告知", now - 1, now - 50)
        val low = profiles.insert("低置信预测", 0.15, "通知推断", now - 1, now - 50)
        val edge = profiles.insert("本学期课程", 0.9, "用户明确告知", now, now - 50)

        assertEquals(listOf(edge), profiles.queryTop(30, now).map { it.id })
        val rows = profiles.listForManagement(now).associateBy { it.id }
        assertEquals(3, rows.size)
        assertTrue(rows.getValue(expired).isExpired)
        assertEquals(0.3, rows.getValue(expired).confidence, 0.0)
        assertEquals("active", rows.getValue(expired).status)
        assertEquals("用户明确告知", rows.getValue(expired).source)
        assertTrue(rows.getValue(low).isExpired)
        assertEquals(0.15, rows.getValue(low).confidence, 0.0)
        assertFalse(rows.getValue(edge).isExpired)
        assertEquals(0.9, rows.getValue(edge).confidence, 0.0)
        helper.readableDatabase.rawQuery("SELECT confidence FROM profile WHERE id = ?", arrayOf(expired.toString())).use {
            assertTrue(it.moveToFirst())
            assertEquals(0.3, it.getDouble(0), 0.0)
        }
        assertEquals(0, profiles.downgradeExpired(now))
    }

    @Test
    fun queryTopEnforcesThirtyAndExplicitUsePromotesAnOlderFact() {
        val ids = (0..30).map { profiles.insert("事实 $it", 1.0, null, null, now + it) }
        val pending = profiles.propose("不能注入", 1.0, "agent", null, now + 31)

        assertEquals(ids.drop(1).reversed(), profiles.queryTop(100, now + 40).map { it.id })
        assertEquals(emptyList<ProfileFact>(), profiles.queryTop(0, now + 40))
        assertEquals(emptyList<ProfileFact>(), profiles.listTopN(now + 40, -1))
        assertFalse(profiles.queryTop(30, now + 40).any { it.id == pending })

        profiles.markUsed(ids.first(), now + 41)
        val top = profiles.queryTop(30, now + 41)
        assertEquals(listOf(ids.first()) + ids.drop(2).reversed(), top.map { it.id })
        assertEquals(1L, profiles.listForManagement(now + 41).first { it.id == ids.first() }.useCount)
    }

    @Test
    fun activatingAFactEvictsTheLeastRecentEffectiveFactWithoutDeletingHistory() {
        val ids = (0 until 30).map { profiles.insert("事实 $it", 1.0, null, null, now + it) }
        val expired = profiles.insert("已过期", 1.0, "用户明确告知", now - 1, now - 10)
        val pending = profiles.propose("仍待确认", 0.8, "通知推断", null, now + 30)
        val confirmed = profiles.propose("待确认的旧信息", 0.8, "文件推断", null, now - 10)
        profiles.markUsed(ids.first(), now + 31)

        assertTrue(profiles.confirm(confirmed, now + 32))
        val rows = profiles.listForManagement(now + 32).associateBy { it.id }
        assertEquals("inactive", rows.getValue(ids[1]).status)
        assertEquals("active", rows.getValue(ids.first()).status)
        assertEquals("active", rows.getValue(confirmed).status)
        assertEquals("pending", rows.getValue(pending).status)
        assertTrue(rows.getValue(expired).isExpired)
        val top = profiles.queryTop(100, now + 32).map { it.id }
        assertEquals(30, top.size)
        assertTrue(confirmed in top)
        assertFalse(ids[1] in top)
    }

    @Test
    fun concurrentUseIncrementsEveryHitAndKeepsLatestTimestamp() {
        val id = profiles.insert("频繁使用", 1.0, null, null, now)
        val pool = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        try {
            val writes = (1..20).reversed().map { delta ->
                pool.submit {
                    start.await()
                    profiles.markUsed(id, now + delta)
                }
            }
            start.countDown()
            writes.forEach { it.get(10, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
            pool.awaitTermination(10, TimeUnit.SECONDS)
        }
        val entry = profiles.listForManagement(now + 21).single()
        assertEquals(20L, entry.useCount)
        assertEquals(now + 20, entry.lastUsed)
    }
}
