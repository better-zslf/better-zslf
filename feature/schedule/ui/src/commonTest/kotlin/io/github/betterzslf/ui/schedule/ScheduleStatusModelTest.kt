package io.github.betterzslf.ui.schedule

import io.github.betterzslf.core.text.AppText
import io.github.betterzslf.feature.schedule.ScheduleCourse
import io.github.betterzslf.feature.schedule.ScheduleSnapshot
import io.github.betterzslf.feature.schedule.ScheduleTerm
import io.github.betterzslf.feature.schedule.runtime.ScheduleState
import io.github.betterzslf.feature.schedule.runtime.atServiceHours
import kotlin.time.Instant
import kotlin.test.*

/**
 * The status rows are the page's entire explanation of its own state, so the exclusivity rules are
 * pinned here rather than left to whatever each page remembered to check.
 *
 * Two of these tests exist because of a real defect: the week board kept its own "is anything
 * wrong" gate, which omitted [ScheduleState.serviceClosed], so a board left open across 23:00 said
 * nothing at all. The fix makes the renderer emit nothing for a healthy board, which is only safe
 * if that is actually true -- hence [healthyBoardEmitsNoRows].
 */
class ScheduleStatusModelTest {
    private val term = ScheduleTerm("fixture-term", "Fixture term", isDefault = true)
    private val snapshot = ScheduleSnapshot(term, listOf(
        ScheduleCourse("fixture-course", "Fixture course", dayOfWeek = 1, periods = listOf(1), weeks = listOf(9))
    ), weekMondays = mapOf(9 to "2026-10-26"))
    private fun cached(closed: Boolean = false) = ScheduleState(owner = "fixture-owner",
        boundAccount = "fixture-account", selectedWeek = 9, snapshot = snapshot, serviceClosed = closed)
    private fun uncached(closed: Boolean = false) = ScheduleState(owner = "fixture-owner",
        boundAccount = "fixture-account", serviceClosed = closed)

    /** The precondition of the unconditional renderer: a healthy board adds no rows. */
    @Test fun healthyBoardEmitsNoRows() {
        assertEquals(emptyList(), scheduleStatusRows(cached()))
        assertEquals(emptyList(), scheduleStatusRows(uncached()))
    }

    @Test fun aBoardLeftOpenUpdatesAtBothCutoffsWithoutARuntimeEvent() {
        val before = Instant.parse("2026-12-05T14:59:59.999Z").toEpochMilliseconds()
        val reopen = Instant.parse("2026-12-05T22:00:00Z").toEpochMilliseconds()
        val cachedBoard = cached()
        assertTrue(scheduleStatusRows(cachedBoard.atServiceHours(before)).isEmpty())
        val closed = cachedBoard.atServiceHours(before + 1)
        assertSame(cachedBoard.snapshot, closed.snapshot)
        assertEquals(listOf(ScheduleStatusRow.ServiceClosed(AppText.Schedule.CACHE_ONLY)), scheduleStatusRows(closed))
        assertTrue(scheduleStatusRows(closed.atServiceHours(reopen)).isEmpty())
        assertEquals(listOf(ScheduleStatusRow.ServiceClosed(AppText.Schedule.CACHE_ONLY_NO_CACHE)),
            scheduleStatusRows(uncached().atServiceHours(reopen - 1)))
    }

    /** With nothing cached the same row must state the reopening time, not "cache is viewable". */
    @Test fun theShutdownSentenceMatchesWhatIsActuallyReadable() {
        assertEquals(ScheduleStatusRow.ServiceClosed(AppText.Schedule.CACHE_ONLY_NO_CACHE),
            scheduleStatusRows(uncached(closed = true)).single())
        assertEquals(AppText.Schedule.CACHE_ONLY, scheduleServiceClosedCopy(cached(closed = true)))
        assertEquals(AppText.Schedule.CACHE_ONLY_NO_CACHE, scheduleServiceClosedCopy(uncached(closed = true)))
    }

    @Test fun storageFailureIsReportedRegardlessOfTheWindow() {
        for (closed in listOf(false, true)) {
            val rows = scheduleStatusRows(cached(closed).copy(storageFailure = true))
            assertTrue(ScheduleStatusRow.StorageFailure in rows, "closed=$closed")
        }
    }

    @Test fun reauthenticationWinsOverPlainSyncingAndNeverShowsBoth() {
        val both = scheduleStatusRows(cached().copy(busy = true, reauthenticating = true))
        assertTrue(ScheduleStatusRow.Reauthenticating in both)
        assertTrue(ScheduleStatusRow.Syncing !in both)
        assertEquals(listOf(ScheduleStatusRow.Syncing), scheduleStatusRows(cached().copy(busy = true)))
    }

    /** A first sync has no board to keep reading, so it is the page body, not a status row. */
    @Test fun syncingWithoutABoardIsNotAStatusRow() {
        assertTrue(ScheduleStatusRow.Syncing !in scheduleStatusRows(uncached().copy(busy = true)))
    }

    /**
     * Every transport message that only restates "nothing can be fetched now" is dropped while the
     * door is shut. Its advice is wrong until 06:00 and it would contradict the shutdown row.
     */
    @Test fun theShutdownSuppressesOnlyMessagesThatRepeatIt() {
        val repeated = listOf(AppText.Schedule.NO_CACHE, AppText.Schedule.CACHE_RETAINED_HINT)
        for (message in repeated) {
            assertNull(scheduleRuntimeMessage(cached(closed = true).copy(message = message)), message)
            assertEquals(message, scheduleRuntimeMessage(cached().copy(message = message)), message)
            val rows = scheduleStatusRows(cached(closed = true).copy(message = message))
            assertTrue(rows.none { it is ScheduleStatusRow.Message }, message)
        }
    }

    /**
     * The credential sentence belongs to [ScheduleStatusRow.NeedsCredentials], which also renders the
     * recovery button. Forwarding it as a message row too printed the same line twice, with only one
     * of the two able to do anything -- the duplicate this whole model exists to remove.
     */
    @Test fun theCredentialSentenceIsNeverAlsoAMessageRow() {
        for (closed in listOf(false, true)) {
            val state = cached(closed).copy(message = AppText.Schedule.CREDENTIALS_REQUIRED, needsCredentials = true)
            assertNull(scheduleRuntimeMessage(state), "closed=$closed")
            val rows = scheduleStatusRows(state)
            assertTrue(rows.none { it is ScheduleStatusRow.Message }, "closed=$closed")
            assertEquals(1, rows.count { it == ScheduleStatusRow.NeedsCredentials }, "closed=$closed")
        }
    }

    /** A rejected password is still reported once, even when the runtime did not repeat it. */
    @Test fun aRejectedPasswordIsReportedEvenWithoutTheMessage() {
        val rows = scheduleStatusRows(cached().copy(needsCredentials = true))
        assertEquals(listOf(ScheduleStatusRow.NeedsCredentials), rows)
    }

    /** A storage, native or parse failure is a genuine problem the shutdown does not explain. */
    @Test fun genuineFailuresSurviveTheShutdown() {
        val genuine = listOf(AppText.Schedule.STORAGE_FAILURE, AppText.Schedule.NATIVE_UPDATE_FAILED,
            AppText.Schedule.PERIODS_INVALID, AppText.Schedule.UNBIND_FAILED, AppText.Schedule.PARTIAL_PARSE_RETAINED)
        for (message in genuine) {
            assertEquals(message, scheduleRuntimeMessage(cached(closed = true).copy(message = message)), message)
            assertEquals(message, scheduleRuntimeMessage(cached().copy(message = message)), message)
            val rows = scheduleStatusRows(cached(closed = true).copy(message = message))
            assertTrue(rows.any { it is ScheduleStatusRow.Message && it.text == message }, message)
        }
    }

    @Test fun blankMessagesAreNotRows() {
        for (message in listOf(null, "", "   ")) {
            assertNull(scheduleRuntimeMessage(cached().copy(message = message)))
            assertTrue(scheduleStatusRows(cached().copy(message = message)).isEmpty(), "message=[$message]")
        }
    }

    @Test fun aMessageKnowsWhetherItStillHasABoardToPointAt() {
        val withCache = scheduleStatusRows(cached().copy(message = AppText.Schedule.STORAGE_FAILURE))
            .filterIsInstance<ScheduleStatusRow.Message>().single()
        assertTrue(withCache.retainsCache)
        val withoutCache = scheduleStatusRows(uncached().copy(message = AppText.Schedule.STORAGE_FAILURE))
            .filterIsInstance<ScheduleStatusRow.Message>().single()
        assertFalse(withoutCache.retainsCache)
    }

    /**
     * A rejected password is a fact the runtime only learns from a request that actually reached the
     * school, so the shutdown does not explain it away. The row must stay: it is the only recovery
     * the user owns, and it never blocks - it offers the update action.
     */
    @Test fun aRejectedPasswordStaysVisibleAndNeverBlocks() {
        for (closed in listOf(false, true)) {
            assertTrue(ScheduleStatusRow.NeedsCredentials in
                scheduleStatusRows(cached(closed).copy(needsCredentials = true)), "closed=$closed")
        }
    }

    @Test fun partialParsingAndWarningsKeepTheirOrderAndWholeList() {
        val partial = snapshot.copy(complete = false, warnings = listOf("first fixture", "second fixture"))
        val rows = scheduleStatusRows(cached().copy(snapshot = partial))
        assertEquals(2, rows.size)
        assertEquals(ScheduleStatusRow.Partial, rows[0])
        assertEquals(ScheduleStatusRow.Warnings(listOf("first fixture", "second fixture")), rows[1])
    }

    @Test fun warningsAreCopiedSoLaterMutationCannotChangeRenderedRows() {
        val warnings = mutableListOf("fixture warning")
        val rows = scheduleStatusRows(cached().copy(snapshot = snapshot.copy(warnings = warnings)))
        warnings += "late fixture warning"
        assertEquals(ScheduleStatusRow.Warnings(listOf("fixture warning")), rows.last())
    }

    @Test fun rowOrderIsFailuresThenActivityThenTheShutdownThenDataQuality() {
        val rows = scheduleStatusRows(cached(closed = true).copy(storageFailure = true, busy = true,
            message = AppText.Schedule.NATIVE_UPDATE_FAILED, snapshot = snapshot.copy(complete = false)))
        assertIs<ScheduleStatusRow.StorageFailure>(rows[0])
        assertIs<ScheduleStatusRow.Syncing>(rows[1])
        assertIs<ScheduleStatusRow.ServiceClosed>(rows[2])
        assertIs<ScheduleStatusRow.Message>(rows[3])
        assertIs<ScheduleStatusRow.Partial>(rows[4])
    }

    /**
     * The rows never decide whether a control works: gating a button on a flag that is refreshed by
     * a request cannot be correct, because the flag cannot change while no request is allowed. This
     * asserts the row carries copy only, so no page can be tempted to reuse it as a gate.
     */
    @Test fun theShutdownRowCarriesCopyAndNothingElse() {
        val row = assertIs<ScheduleStatusRow.ServiceClosed>(scheduleStatusRows(cached(closed = true)).single())
        assertEquals(AppText.Schedule.CACHE_ONLY, row.text)
    }
}
