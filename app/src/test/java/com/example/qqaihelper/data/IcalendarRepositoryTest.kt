package com.example.qqaihelper.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.data.IcalendarExchange.Candidate
import java.time.Instant
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IcalendarRepositoryTest {
    private lateinit var context: Context
    private lateinit var helper: ScheduleDbHelper
    private lateinit var repository: IcalendarRepository
    private val zone = ZoneId.of("America/New_York")
    private val clock = object : Clock { override fun now() = NOW }

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(DATABASE)
        helper = ScheduleDbHelper(context, DATABASE)
        helper.writableDatabase
        repository = IcalendarRepository(helper, clock, zone)
    }

    @After fun tearDown() {
        helper.close()
        context.deleteDatabase(DATABASE)
    }

    @Test fun previewSeparatesDuplicatesAndConflictsAndCommitRechecksUid() {
        val start = "2027-03-15T14:00:00.000Z"
        val duplicate = Candidate("remote-1", "Existing", start, null, false)
        val new = Candidate("remote-2", "New event", "2027-03-16T14:00:00.000Z", null, false)
        val conflict = Candidate("remote-3", "Conflict", "2027-03-17T14:30:00.000Z", null, false)
        val preview = repository.preview(IcalendarExchange(zone).encode(listOf(duplicate, new, conflict)).byteInputStream())
        assertEquals(listOf(IcalendarRepository.State.NEW, IcalendarRepository.State.NEW, IcalendarRepository.State.NEW), preview.rows.map { it.state })

        val itemId = repository.commit(preview, setOf(0)).single()
        assertEquals("Existing", ItemRepository(helper).get(itemId)?.title)
        val repeated = repository.preview(IcalendarExchange(zone).encode(listOf(duplicate, new, conflict)).byteInputStream())
        assertEquals(IcalendarRepository.State.DUPLICATE, repeated.rows[0].state)
        assertTrue(repository.commit(repeated, setOf(1)).isNotEmpty())

        val overlapping = Candidate("remote-4", "Overlaps", "2027-03-15T14:30:00.000Z", null, false)
        val conflictPreview = repository.preview(IcalendarExchange(zone).encode(listOf(overlapping)).byteInputStream())
        assertEquals(IcalendarRepository.State.CONFLICT, conflictPreview.rows.single().state)
        assertFalse(conflictPreview.rows.single().state == IcalendarRepository.State.NEW)
    }

    @Test fun allDayWindowAndDailyRecurrencePreserveLocalTimeAcrossDst() {
        val allDayStart = Instant.parse("2027-03-14T05:00:00Z").toEpochMilli()
        val allDayEnd = Instant.parse("2027-03-16T03:59:59.999Z").toEpochMilli()
        val dailyStart = Instant.parse("2027-03-12T13:00:00Z").toEpochMilli()
        val rows = listOf(
            Candidate("all-day", "Conference", ScheduleTime.iso(allDayStart), ScheduleTime.iso(allDayEnd), true),
            Candidate("series", "Daily call", ScheduleTime.iso(dailyStart), null, false, "FREQ=DAILY;UNTIL=2027-03-14T12:00:00.000Z"),
        )
        val preview = repository.preview(IcalendarExchange(zone).encode(rows).byteInputStream())
        val ids = repository.commit(preview, setOf(0, 1))
        val importedAllDay = requireNotNull(ItemRepository(helper).get(ids[0]))
        val importedSeries = requireNotNull(ItemRepository(helper).get(ids[1]))
        assertEquals(ScheduleTime.iso(allDayEnd), importedAllDay.dueAt)
        assertEquals("2027-03-14 至 2027-03-15", importedAllDay.dueRaw)
        assertEquals("FREQ=DAILY;UNTIL=2027-03-14T12:00:00.000Z", importedSeries.rrule)
        assertEquals("2027-03-13T13:00:00.000Z", importedSeries.nextOccurrence)
        assertEquals(
            "2027-03-14T12:00:00.000Z",
            ScheduleTime.iso(RecurrenceCalculator.next(
                ScheduleTime.epoch(importedSeries.nextOccurrence!!), dailyStart,
                importedSeries.rrule!!, zone,
            )!!),
        )
        assertEquals(IcalendarExchange.SOURCE, importedSeries.sourceApp)
        assertEquals("series", importedSeries.sourceSender)
    }

    @Test fun exportUsesStableImportedUidAndWritesAllDayEndExclusively() {
        val start = Instant.parse("2027-03-14T05:00:00Z").toEpochMilli()
        val end = Instant.parse("2027-03-15T03:59:59.999Z").toEpochMilli()
        val candidate = Candidate("stable-uid", "All day", ScheduleTime.iso(start), ScheduleTime.iso(end), true)
        val id = repository.commit(repository.preview(IcalendarExchange(zone).encode(listOf(candidate)).byteInputStream()), setOf(0)).single()
        val output = repository.export()

        assertEquals(1, output.count)
        assertTrue(output.body.contains("UID:stable-uid"))
        assertTrue(output.body.contains("DTEND;VALUE=DATE:20270315"))
        val roundTrip = IcalendarExchange(zone).preview(output.body).single()
        assertEquals("stable-uid", roundTrip.uid)
        assertEquals(id, ItemRepository(helper).get(id)?.id)
    }

    private companion object {
        const val DATABASE = "ical-repository-test.db"
        val NOW = Instant.parse("2027-03-13T12:00:00Z").toEpochMilli()
    }
}
