package io.github.betterzslf.platform

import io.github.betterzslf.feature.schedule.ScheduleLiveBlock
import io.github.betterzslf.feature.schedule.ScheduleLivePhase
import io.github.betterzslf.feature.schedule.scheduleLiveState
import io.github.betterzslf.feature.schedule.scheduleTodayOccurrences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class ScheduleNativeLiveRefreshTest {
    private val morning = lesson("morning", "2026-12-02", "00:00", "00:45") // 08:00 school time
    private val next = lesson("next", "2026-12-02", "00:55", "01:40")
    private val afternoon = lesson("afternoon", "2026-12-02", "06:30", "07:15")

    @Test
    fun liveOnlySchedulesTheCountdownWindowEvenWithNoVisibleCard() {
        val now = at("2026-12-02T04:00:00Z")
        assertEquals(ScheduleNativeLiveRefresh(at("2026-12-02T05:00:00Z"), null),
            scheduleNativeLiveRefresh(listOf(morning, afternoon), now))
    }

    @Test
    fun activeCardKeepsTheBellAndProgressAsSeparateTimes() {
        val now = at("2026-12-02T00:04:27Z")
        assertEquals(ScheduleNativeLiveRefresh(morning.endsAtMillis, at("2026-12-02T00:05:00Z")),
            scheduleNativeLiveRefresh(listOf(morning, next), now))
    }

    @Test
    fun onlyFlymePayloadRequestsWakeupAndItsNativeFallbackDoesNot() {
        for (vendor in ScheduleVendor.entries) {
            assertEquals(vendor == ScheduleVendor.MEIZU, scheduleNativeLiveProgressNeedsWakeup(vendor, vendorPosted = true))
            assertEquals(false, scheduleNativeLiveProgressNeedsWakeup(vendor, vendorPosted = false))
        }
    }

    @Test
    fun classEndAndNextStartDoNotDependOnAProgressTickArriving() {
        val day = listOf(morning, next)
        val lastMinute = morning.endsAtMillis - 10_000L
        assertEquals(ScheduleNativeLiveRefresh(morning.endsAtMillis, null), scheduleNativeLiveRefresh(day, lastMinute))
        val atBell = scheduleNativeLiveRefresh(day, morning.endsAtMillis)
        assertEquals(next.startsAtMillis, atBell.transitionAtMillis)
        assertEquals(at("2026-12-02T00:46:00Z"), atBell.progressAtMillis)
        assertEquals(ScheduleLivePhase.BEFORE_NEXT, state(day, morning.endsAtMillis).phase)
        assertEquals(ScheduleLivePhase.IN_CLASS, state(day, next.startsAtMillis).phase)
        assertEquals(ScheduleNativeLiveRefresh(null, null), scheduleNativeLiveRefresh(day, next.endsAtMillis))
    }

    @Test
    fun missedTickUsesActualTimeAndDoesNotBackfillPastStates() {
        val day = listOf(morning, next)
        val old = state(day, morning.startsAtMillis)
        val now = next.startsAtMillis + 153_000L
        val late = state(day, now)
        assertEquals("next", late.courseName)
        assertEquals(ScheduleLivePhase.IN_CLASS, late.phase)
        assertTrue(late.progress!! > old.progress!!)
        assertEquals(at("2026-12-02T00:58:00Z"), scheduleNativeLiveRefresh(day, now).progressAtMillis)
    }

    @Test
    fun tomorrowCannotShowACountdownBeforeSchoolMidnight() {
        val tomorrow = lesson("early", "2026-12-03", "16:20", "17:05", utcDate = "2026-12-02")
        val midnight = at("2026-12-02T16:00:00Z")
        assertEquals(ScheduleNativeLiveRefresh(midnight, null), scheduleNativeLiveRefresh(listOf(tomorrow), midnight - 1L))
        assertEquals(ScheduleLivePhase.NONE, state(listOf(tomorrow), midnight - 1L).phase)
        assertEquals(ScheduleLivePhase.BEFORE_NEXT, state(listOf(tomorrow), midnight).phase)
    }

    @Test
    fun noUpcomingOccurrenceHasNoLiveWakeups() {
        val plan = scheduleNativeLiveRefresh(emptyList(), morning.startsAtMillis)
        assertNull(plan.transitionAtMillis)
        assertNull(plan.progressAtMillis)
    }

    private fun at(iso: String): Long = Instant.parse(iso).toEpochMilliseconds()

    private fun lesson(id: String, date: String, start: String, end: String, utcDate: String = date) =
        ScheduleNativeOccurrence(id, id, date = date, startsAtMillis = at("${utcDate}T$start:00Z"),
            endsAtMillis = at("${utcDate}T$end:00Z"))

    private fun state(lessons: List<ScheduleNativeOccurrence>, now: Long) = scheduleLiveState(
        scheduleTodayOccurrences(lessons, now).map { ScheduleLiveBlock(it.id, it.title, it.location, it.startsAtMillis, it.endsAtMillis) }, now)
}
