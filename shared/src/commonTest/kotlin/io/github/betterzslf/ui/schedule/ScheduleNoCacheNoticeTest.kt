package io.github.betterzslf.ui.schedule

import io.github.betterzslf.core.text.AppText
import io.github.betterzslf.feature.schedule.ScheduleCourse
import io.github.betterzslf.feature.schedule.ScheduleSnapshot
import io.github.betterzslf.feature.schedule.ScheduleTerm
import io.github.betterzslf.feature.schedule.runtime.ScheduleState
import kotlin.test.*

/**
 * "Nothing is cached" used to be explained twice: once by the runtime-message row that
 * `scheduleStatusItems` renders, and once by a banner this page printed itself. On a failed sync
 * that produced the same sentence in two places; a closed window produced two *different*
 * sentences, the second telling the user to connect to a door that was shut.
 *
 * The notice's job is therefore to yield to every condition that already produces a row. The row
 * conditions themselves are pinned in the schedule UI module's `ScheduleStatusModelTest`; this test
 * pins the yielding, which is the half that lives here and the half that regressed.
 */
class ScheduleNoCacheNoticeTest {
    private val snapshot = ScheduleSnapshot(
        ScheduleTerm("fixture-term", "Fixture term", isDefault = true),
        listOf(ScheduleCourse("fixture-course", "Fixture course", dayOfWeek = 1, periods = listOf(1), weeks = listOf(9))),
        weekMondays = mapOf(9 to "2026-10-26"),
    )
    private fun uncached() = ScheduleState(owner = "fixture-owner", boundAccount = "fixture-account")

    /** Nothing else explains it, so the body states the plain advice exactly once. */
    @Test fun theBodySpeaksOnlyWhenNoRowDoes() {
        assertEquals(AppText.Schedule.NO_CACHE, scheduleNoCacheNotice(uncached()))
    }

    /** The runtime's own message is already a row; repeating it here is the duplicate. */
    @Test fun aRuntimeMessageIsNotEchoedByTheBody() {
        for (message in listOf(AppText.Schedule.NO_CACHE, AppText.Schedule.STORAGE_FAILURE,
            AppText.Schedule.NATIVE_UPDATE_FAILED, AppText.Schedule.CACHE_RETAINED_HINT)) {
            assertNull(scheduleNoCacheNotice(uncached().copy(message = message)), message)
        }
    }

    /** Blank is not a message: it must not suppress the advice the user actually needs. */
    @Test fun aBlankMessageDoesNotSilenceTheBody() {
        for (blank in listOf("", "   ")) {
            assertEquals(AppText.Schedule.NO_CACHE, scheduleNoCacheNotice(uncached().copy(message = blank)), "[$blank]")
        }
    }

    /** The shutdown row carries the reopening time, so the body must yield to it. */
    @Test fun theShutdownRowIsNeverContradictedByTheBody() {
        assertNull(scheduleNoCacheNotice(uncached().copy(serviceClosed = true)))
        // Even alongside a message the shutdown suppresses, the shutdown still owns the sentence.
        assertNull(scheduleNoCacheNotice(uncached().copy(serviceClosed = true,
            message = AppText.Schedule.NO_CACHE)))
    }

    /** A rejected password has its own row with the recovery action; the body adds nothing. */
    @Test fun theCredentialRowIsNotRestated() {
        assertNull(scheduleNoCacheNotice(uncached().copy(needsCredentials = true)))
        assertNull(scheduleNoCacheNotice(uncached().copy(needsCredentials = true, serviceClosed = true)))
    }

    /** A board that exists never needs the no-cache body, whatever it is called with. */
    @Test fun aBoardNeverShowsTheNoCacheBody() {
        val cached = uncached().copy(snapshot = snapshot)
        assertNull(scheduleNoCacheNotice(cached))
        assertNull(scheduleNoCacheNotice(cached.copy(serviceClosed = true)))
        assertNull(scheduleNoCacheNotice(cached.copy(message = AppText.Schedule.NO_CACHE)))
        assertNull(scheduleNoCacheNotice(cached.copy(needsCredentials = true)))
    }

    /**
     * The notice never invents copy: it either says the one shared no-cache sentence or says
     * nothing, so this page cannot drift from the catalog the rest of the app uses.
     */
    @Test fun theNoticeUsesOnlyTheCatalogSentenceOrSilence() {
        val states = listOf(
            uncached(),
            uncached().copy(serviceClosed = true),
            uncached().copy(message = AppText.Schedule.NO_CACHE),
            uncached().copy(message = AppText.Schedule.NATIVE_UPDATE_FAILED),
            uncached().copy(needsCredentials = true),
            uncached().copy(serviceClosed = true, message = AppText.Schedule.NO_CACHE, needsCredentials = true),
            uncached().copy(snapshot = snapshot),
        )
        for (state in states) {
            val notice = scheduleNoCacheNotice(state)
            assertTrue(notice == null || notice == AppText.Schedule.NO_CACHE, "unexpected notice: $notice")
        }
    }
}
