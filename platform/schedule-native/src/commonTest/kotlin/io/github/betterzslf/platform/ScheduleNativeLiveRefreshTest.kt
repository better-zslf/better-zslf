package io.github.betterzslf.platform

import io.github.betterzslf.feature.schedule.ScheduleLiveBlock
import io.github.betterzslf.feature.schedule.ScheduleLivePhase
import io.github.betterzslf.feature.schedule.scheduleLiveState
import io.github.betterzslf.feature.schedule.scheduleTodayOccurrences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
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
    fun minuteRedrawDoesNotReplaceTheIndependentBellAlarm() {
        val day = listOf(morning, next)
        fun plan(now: Long) = scheduleNativeRedrawPlan(scheduleNativeLiveRefresh(day, now), null, livePosted = true)
        val minute = at("2026-12-02T00:05:00Z")
        assertEquals(ScheduleNativeRedrawPlan(morning.endsAtMillis, minute), plan(minute - 6_000L))
        assertEquals(ScheduleNativeRedrawPlan(morning.endsAtMillis, null), plan(morning.endsAtMillis - 10_000L))
        assertEquals(ScheduleNativeRedrawPlan(next.startsAtMillis, at("2026-12-02T00:46:00Z")), plan(morning.endsAtMillis))
    }

    @Test
    fun noPostedCardHasNoMinuteRedrawAndAnEarlierWidgetBoundaryIsKept() {
        val day = listOf(morning, next)
        val now = at("2026-12-02T00:04:27Z")
        val refresh = scheduleNativeLiveRefresh(day, now)
        val minute = at("2026-12-02T00:05:00Z")
        val earlierWidgetBoundary = now + 4_000L
        assertEquals(ScheduleNativeRedrawPlan(morning.endsAtMillis, null), scheduleNativeRedrawPlan(refresh, null, livePosted = false))
        assertEquals(ScheduleNativeRedrawPlan(earlierWidgetBoundary, minute),
            scheduleNativeRedrawPlan(refresh, earlierWidgetBoundary, livePosted = true))
    }

    @Test
    fun flymeUsesIdleCapableProgressWithoutAServiceButOtherVendorsDoNot() {
        assertEquals(ScheduleNativeProgressDelivery.FLYME_IDLE,
            scheduleNativeProgressDelivery(ScheduleVendor.MEIZU, vendorPosted = true, exactAllowed = true, refreshingInService = false))
        assertEquals(ScheduleNativeProgressDelivery.FLYME_WAKE,
            scheduleNativeProgressDelivery(ScheduleVendor.MEIZU, vendorPosted = true, exactAllowed = true, refreshingInService = true))
        assertEquals(ScheduleNativeProgressDelivery.FLYME_WAKE,
            scheduleNativeProgressDelivery(ScheduleVendor.MEIZU, vendorPosted = true, exactAllowed = false, refreshingInService = false))
        for (vendor in ScheduleVendor.entries) {
            assertEquals(ScheduleNativeProgressDelivery.PASSIVE,
                scheduleNativeProgressDelivery(vendor, vendorPosted = false, exactAllowed = true, refreshingInService = false))
            if (vendor != ScheduleVendor.MEIZU) assertEquals(ScheduleNativeProgressDelivery.PASSIVE,
                scheduleNativeProgressDelivery(vendor, vendorPosted = true, exactAllowed = true, refreshingInService = false))
        }
    }

    @Test
    fun onlyThePostedOccurrenceCoversItsOrdinaryReminderInEitherPhase() {
        val day = listOf(morning, next.copy(title = morning.title), afternoon)
        val before = morning.startsAtMillis - 10 * 60_000L
        val inClass = state(day, morning.startsAtMillis)
        val between = state(day, morning.endsAtMillis)
        assertEquals(morning.id, scheduleNativeCoveredReminder(state(day, before), livePosted = true))
        assertEquals(morning.id, scheduleNativeCoveredReminder(inClass, livePosted = true))
        assertEquals(next.id, scheduleNativeCoveredReminder(between, livePosted = true))
        assertNull(scheduleNativeCoveredReminder(between, livePosted = false))
        assertNull(scheduleNativeCoveredReminder(null, livePosted = false))
        assertNull(scheduleNativeCoveredReminder(state(day, afternoon.endsAtMillis), livePosted = false))
    }

    @Test
    fun identicalTitlesAndStartTimesStillCoverTheBlockActuallyChosen() {
        val ambiguous = morning.copy(id = "same-title-and-clock", endsAtMillis = morning.endsAtMillis + 60_000L)
        val day = listOf(morning, ambiguous, next)
        // Exercise selection independently of the caller's occurrence ordering.
        val live = scheduleLiveState(listOf(ambiguous, morning).map {
            ScheduleLiveBlock(it.id, it.title, it.location, it.startsAtMillis, it.endsAtMillis)
        }, morning.startsAtMillis - 1L)
        assertEquals(ambiguous.id, scheduleNativeCoveredReminder(live, livePosted = true))
        assertEquals(ambiguous.endsAtMillis, assertNotNull(scheduleNativeFlymeTarget("owner", day, live)).endsAtMillis)
    }

    @Test
    fun flymeOptInSurvivesTheStartBellButNotTheEndOrOwnerChange() {
        val day = listOf(morning, next)
        fun target(now: Long, owner: String = "owner-a") = scheduleNativeFlymeTarget(owner, day, state(day, now))
        val beforeBell = morning.startsAtMillis - 8 * 60_000L
        val run = assertNotNull(target(beforeBell))
        assertEquals(ScheduleNativeFlymeTarget("owner-a", morning.id, morning.endsAtMillis), run)
        assertTrue(run.isCurrent(target(morning.startsAtMillis), morning.startsAtMillis))
        assertTrue(run.isCurrent(target(morning.endsAtMillis - 1L), morning.endsAtMillis - 1L))
        assertFalse(run.isCurrent(target(morning.endsAtMillis), morning.endsAtMillis))
        assertFalse(run.isCurrent(target(beforeBell, "owner-b"), beforeBell))
        assertFalse(run.isCurrent(null, beforeBell))
        assertNull(target(next.endsAtMillis))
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
