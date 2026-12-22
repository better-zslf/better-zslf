package io.github.betterzslf.platform

import io.github.betterzslf.feature.schedule.ScheduleLiveBlock
import io.github.betterzslf.feature.schedule.ScheduleLivePhase
import io.github.betterzslf.feature.schedule.scheduleLiveState
import io.github.betterzslf.feature.schedule.scheduleTodayOccurrences
import io.github.betterzslf.schedule.vendor.vendorMinuteCopy
import kotlin.test.Test
import kotlin.test.assertEquals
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
    fun onlyASuccessfullyPostedFlymeCardNeedsWakeups() {
        for (vendor in ScheduleVendor.entries) {
            assertEquals(false, scheduleNativeFlymePosted(vendor, vendorPosted = false))
            assertEquals(vendor == ScheduleVendor.MEIZU, scheduleNativeFlymePosted(vendor, vendorPosted = true))
        }
    }

    @Test
    fun inexactCatchupLeavesRoomForBothBellsAndOrdinaryReminders() {
        val now = at("2026-12-02T01:03:26Z")
        val minute = at("2026-12-02T01:04:00Z")
        val due = at("2026-12-02T01:05:00Z")
        val plan = ScheduleNativeRedrawPlan(at("2026-12-02T02:00:00Z"), minute)
        assertEquals(due, plan.idleCatchupAt(now, null, null))
        assertEquals(due, plan.idleCatchupAt(now, -1L, null)) // elapsed clock reset
        assertNull(plan.copy(progressAtMillis = null).idleCatchupAt(now, null, null))
        assertNull(plan.copy(boundaryAtMillis = null).idleCatchupAt(now, null, null))
        assertEquals(due, plan.idleCatchupAt(now, null, due + 8 * 60_000L))
        assertNull(plan.idleCatchupAt(now, null, due + 8 * 60_000L - 1L))
        assertNull(plan.idleCatchupAt(now, null, minute))
        assertNull(plan.copy(boundaryAtMillis = due + 8 * 60_000L - 1L).idleCatchupAt(now, null, null))
    }

    @Test
    fun successfulMinuteUpdateDefersTheIdleWakeUntilItIsNoLongerNeeded() {
        val bell = at("2026-12-02T02:00:00Z")
        val day = listOf(morning, lesson("ten", "2026-12-02", "02:00", "02:45"))
        fun correction(now: Long) = scheduleNativeRedrawPlan(scheduleNativeLiveRefresh(day, now), null, livePosted = true)
            .idleCatchupAt(now, null, null)
        assertEquals(bell - 9 * 60_000L, correction(bell - 11 * 60_000L))
        assertEquals(bell - 8 * 60_000L, correction(bell - 10 * 60_000L))
        assertNull(correction(bell - 9 * 60_000L))
    }

    @Test
    fun delayedIdleDispatchStartsOneCooldownThatSurvivesInterveningUpdates() {
        val fired = at("2026-12-02T01:08:17Z")
        val bell = at("2026-12-02T02:00:00Z")
        val next = fired + 20 * 60_000L
        fun correction(now: Long, reminder: Long? = null): Long? {
            val plan = ScheduleNativeRedrawPlan(bell, (now / 60_000L + 1L) * 60_000L)
            return plan.idleCatchupAt(now, now - fired, reminder)
        }
        assertEquals(next, correction(fired))
        assertEquals(next, correction(fired + 5 * 60_000L))
        assertNull(correction(fired, next - 60_000L))
        assertNull(correction(fired, next + 60_000L))
        assertEquals(next, correction(fired, next + 8 * 60_000L))
        // A normal refresh near the deadline moves the backstop; no replay of past work.
        assertEquals(at("2026-12-02T01:30:00Z"), correction(next))
        assertNull(correction(at("2026-12-02T01:53:00Z")))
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
        // Exercise selection independently of the caller's occurrence ordering.
        val live = scheduleLiveState(listOf(ambiguous, morning).map {
            ScheduleLiveBlock(it.id, it.title, it.location, it.startsAtMillis, it.endsAtMillis)
        }, morning.startsAtMillis - 1L)
        assertEquals(ambiguous.id, scheduleNativeCoveredReminder(live, livePosted = true))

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
    fun delayedNineOhThreeSnapshotJumpsToThirtyMinutesAtNineThirtyThenChangesPhaseAtTen() {
        val ten = lesson("ten", "2026-12-02", "02:00", "02:45")
        val day = listOf(morning, ten)
        val initial = at("2026-12-02T01:03:00Z")
        val now = at("2026-12-02T01:30:00Z")
        val later = at("2026-12-02T01:31:00Z")
        val old = state(day, initial)
        val current = state(day, now)
        val early = assertNotNull(old.vendorMinuteCopy(initial))
        assertEquals("57 分钟后开始", early.status)
        assertEquals("57分", early.chip)
        val copy = assertNotNull(current.vendorMinuteCopy(now))
        assertEquals("30 分钟后开始", copy.status)
        assertEquals("30分", copy.chip)
        assertEquals(ten.startsAtMillis, copy.deadlineAtMillis)
        assertTrue(assertNotNull(current.progress) > assertNotNull(old.progress))
        assertEquals(ScheduleNativeLiveRefresh(ten.startsAtMillis, later), scheduleNativeLiveRefresh(day, now))
        assertEquals("29分", state(day, later).vendorMinuteCopy(later)?.chip)
        assertNull(current.vendorMinuteCopy(ten.startsAtMillis))
        val atBell = state(day, ten.startsAtMillis)
        assertEquals(ScheduleLivePhase.IN_CLASS, atBell.phase)
        val inClass = assertNotNull(atBell.vendorMinuteCopy(ten.startsAtMillis))
        assertEquals("剩余 45 分钟", inClass.status)
        assertEquals("45分", inClass.chip)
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
