package io.github.betterzslf.feature.home.presentation

import io.github.betterzslf.feature.schedule.SCHEDULE_TIME_ZONE_ID
import io.github.betterzslf.feature.schedule.ScheduleCourse
import io.github.betterzslf.feature.schedule.ScheduleSnapshot
import io.github.betterzslf.feature.schedule.ScheduleTerm
import io.github.betterzslf.feature.schedule.defaultSchedulePeriods
import kotlin.test.*
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/**
 * The nightly closure reaches the home hero *only* through the empty-timetable branch.
 *
 * The distinction matters because the two cases need opposite behaviour: an absent timetable has
 * nothing to show and must say why, while a cached timetable is real data that must keep being
 * rendered exactly as before -- at 02:00 the cache is the only thing the user has, and blanking or
 * re-labelling it would be the bug, not the fix.
 */
class HomeServiceClosedTest {
    private val term = ScheduleTerm("fixture-term", "Fixture term", isDefault = true)
    private val periods = defaultSchedulePeriods()
    /**
     * Week 9 Monday is 2026-10-26, so day 27 is its Tuesday. Reading at 02:00 on 2026-10-27 is
     * therefore inside the window *and* on a day the fixture timetable has a class -- which is what
     * makes the cached-board assertions meaningful rather than accidentally empty.
     */
    private fun at(hour: Int = 2): Long =
        LocalDateTime(2026, 10, 27, hour, 0).toInstant(TimeZone.of(SCHEDULE_TIME_ZONE_ID)).toEpochMilliseconds()
    private fun course(id: String = "course", day: Int = 2) =
        ScheduleCourse(id, "Fixture course", "Fixture teacher", "Room", day, listOf(1), listOf(9))
    private fun snapshot(vararg courses: ScheduleCourse) =
        ScheduleSnapshot(term, courses.toList(), mapOf(9 to "2026-10-26"))

    /** The audit item: a bound slot with nothing cached inside the window is a closure, not a failure. */
    @Test fun boundWithoutACacheInsideTheWindowReportsMaintenanceNotUnsynced() {
        val state = homeUiState(HomeInput(null, periods, 9, at(), isBound = true, serviceClosed = true))
        assertEquals(HomeHeroMode.UNAVAILABLE, state.hero.mode)
        assertEquals(HomeUnavailableReason.MAINTENANCE, state.hero.reason)
        assertTrue(state.today.isEmpty())
        assertNull(state.hero.course)
    }

    @Test fun theSameEmptySlotOutsideTheWindowStillSaysUnsynced() {
        val state = homeUiState(HomeInput(null, periods, 9, at(hour = 9), isBound = true, serviceClosed = false))
        assertEquals(HomeUnavailableReason.UNSYNCED, state.hero.reason)
    }

    /** A healthy cached board is unchanged by the closure: same mode, same rows, same targets. */
    @Test fun aHealthyCachedBoardIsIdenticalWithAndWithoutTheClosure() {
        val open = homeUiState(HomeInput(snapshot(course()), periods, 9, at(hour = 1), isBound = true,
            serviceClosed = false))
        val closed = homeUiState(HomeInput(snapshot(course()), periods, 9, at(hour = 1), isBound = true,
            serviceClosed = true))
        assertEquals(open.hero.mode, closed.hero.mode)
        assertNotEquals(HomeHeroMode.UNAVAILABLE, closed.hero.mode)
        assertNull(closed.hero.reason)
        assertEquals(open.today.map { it.start }, closed.today.map { it.start })
        assertEquals(open.today.single().occurrence.occurrenceId, closed.today.single().occurrence.occurrenceId)
    }

    /** Nor does the closure reach a cache-backed day: D/E/G keep their own meaning. */
    @Test fun cachedDayStatesSurviveTheClosure() {
        // Monday of week 9 is 2026-10-26; read its evening, when today's class has finished.
        val evening = LocalDateTime(2026, 10, 26, 21, 0)
            .toInstant(TimeZone.of(SCHEDULE_TIME_ZONE_ID)).toEpochMilliseconds()
        val done = homeUiState(HomeInput(snapshot(course(day = 1)), periods, 9, evening,
            isBound = true, serviceClosed = true))
        assertEquals(HomeHeroMode.DONE_TODAY, done.hero.mode)
        assertNull(done.hero.reason)
    }

    /** Unbound outranks the closure: there is no timetable and no binding, so binding is the fix. */
    @Test fun unboundOutranksTheClosure() {
        val state = homeUiState(HomeInput(null, periods, 9, at(), isBound = false, serviceClosed = true))
        assertEquals(HomeUnavailableReason.UNBOUND, state.hero.reason)
        assertNotNull(state.eventFor(HomeAction.BIND_SCHEDULE))
    }

    /**
     * The maintenance hero offers the timetable, never a sync the school would refuse for the rest
     * of the night, and never the binding prompt for an account that is already bound.
     */
    @Test fun theMaintenanceHeroOffersNoSyncItCannotPerform() {
        val state = homeUiState(HomeInput(null, periods, 9, at(), isBound = true, serviceClosed = true))
        assertEquals(HomeUnavailableReason.MAINTENANCE, state.hero.reason)
        assertNull(state.eventFor(HomeAction.BIND_SCHEDULE))
        assertNotNull(state.eventFor(HomeAction.OPEN_TIMETABLE))
    }

    /** An incomplete snapshot is still a data problem first, whatever the clock says. */
    @Test fun anIncompleteSnapshotIsPartialEvenInsideTheWindow() {
        val partial = ScheduleSnapshot(term, listOf(course()), mapOf(9 to "2026-10-26"), complete = false)
        val state = homeUiState(HomeInput(partial, periods, 9, at(), isBound = true, serviceClosed = true))
        assertEquals(HomeUnavailableReason.PARTIAL, state.hero.reason)
    }

    /** The default stays the pre-existing behaviour so callers that do not pass the flag are unaffected. */
    @Test fun theFlagDefaultsToOpenSoExistingCallSitesAreUnchanged() {
        assertEquals(false, HomeInput(null, periods, 9, at(), isBound = true).serviceClosed)
        assertEquals(HomeUnavailableReason.UNSYNCED,
            homeUiState(HomeInput(null, periods, 9, at(), isBound = true)).hero.reason)
    }
}
