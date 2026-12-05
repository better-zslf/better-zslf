package io.github.betterzslf.ui.schedule

import io.github.betterzslf.core.text.AppText
import io.github.betterzslf.feature.schedule.runtime.ScheduleState

/**
 * The timetable's status rows as data, so the copy and exclusivity rules are testable without
 * Compose. [scheduleStatusItems] renders exactly this list, in this order, and nothing else decides
 * what a page shows.
 *
 * These rules exist because the same state can describe two different situations, and a row that is
 * right for one is actively wrong for the other:
 *
 * - A healthy timetable needs no rows at all. That is what makes it safe for every page to call the
 *   renderer unconditionally instead of keeping its own "is anything wrong" gate -- which is exactly
 *   how the nightly shutdown went unreported on a board that stayed open across 23:00.
 * - The shutdown is one row, and its sentence is chosen by what the user can still read: the cache,
 *   or the reopening time. Pages no longer restate it, so the two can no longer contradict each other.
 * - A transport message that only restates the shutdown is not rendered beside the shutdown row.
 *
 * The pages adjust the display snapshot with their minute clock, so the notice changes even when
 * no request or lifecycle event occurs. That adjustment is copy-only; the runtime independently
 * checks the exact clock before starting an operation, and local controls stay available.
 */
internal sealed interface ScheduleStatusRow {
    /** The local store could not be read or written; never silently cleared. */
    data object StorageFailure : ScheduleStatusRow

    /** An expired academic session is being re-established. */
    data object Reauthenticating : ScheduleStatusRow

    /** A sync is running while a cached board stays readable. */
    data object Syncing : ScheduleStatusRow

    /** The school door is shut for the night; the copy says what is still readable. */
    data class ServiceClosed(val text: String) : ScheduleStatusRow

    /** A genuine runtime message, already filtered by [scheduleRuntimeMessage]. */
    data class Message(val text: String, val retainsCache: Boolean) : ScheduleStatusRow

    /** The saved academic password was rejected and only the user can fix it. */
    data object NeedsCredentials : ScheduleStatusRow

    /** Parsing kept a partial result; the board is not a complete term. */
    data object Partial : ScheduleStatusRow

    /** Course- and remark-level notes returned by the school. */
    data class Warnings(val items: List<String>) : ScheduleStatusRow
}

/**
 * Row order is the reading order of the page: failures, activity, the shutdown, then data quality.
 *
 * The shutdown row is emitted for every page, cache or not, because it is the only place the
 * reopening time is stated and pages are no longer allowed to restate it. It is listed *after* the
 * activity rows so "正在同步" does not read as the answer to "why is nothing loading".
 */
internal fun scheduleStatusRows(state: ScheduleState): List<ScheduleStatusRow> = buildList {
    if (state.storageFailure) add(ScheduleStatusRow.StorageFailure)
    if (state.reauthenticating) add(ScheduleStatusRow.Reauthenticating)
    else if (state.busy && state.snapshot != null) add(ScheduleStatusRow.Syncing)
    if (state.serviceClosed) add(ScheduleStatusRow.ServiceClosed(scheduleServiceClosedCopy(state)))
    scheduleRuntimeMessage(state)?.let { add(ScheduleStatusRow.Message(it, state.snapshot != null)) }
    // A rejected password is a genuine state, and the runtime only learns it from a request that
    // actually reached the school. Hiding it behind the shutdown would hide the one recovery the
    // user owns, and the row never blocks: it offers the update action, which is what a night
    // outage also needs in the morning.
    if (state.needsCredentials) add(ScheduleStatusRow.NeedsCredentials)
    state.snapshot?.let { snapshot ->
        if (!snapshot.complete) add(ScheduleStatusRow.Partial)
        if (snapshot.warnings.isNotEmpty()) add(ScheduleStatusRow.Warnings(snapshot.warnings.toList()))
    }
}

/**
 * The single sentence for the nightly shutdown, chosen by what the user can actually still do.
 *
 * With a cache, the honest sentence is "the cache is what you can read"; without one there is
 * nothing to read, so the sentence has to be the reopening time instead of an empty promise.
 * Local-settings pages (period calibration, reminders) reuse this: the academic system is what is
 * shut, the local edit still saves.
 */
internal fun scheduleServiceClosedCopy(state: ScheduleState): String =
    if (state.snapshot == null) AppText.Schedule.CACHE_ONLY_NO_CACHE else AppText.Schedule.CACHE_ONLY

/**
 * The runtime message that is still worth a row.
 *
 * [AppText.Schedule.CREDENTIALS_REQUIRED] never gets one, open or closed: [ScheduleStatusRow.NeedsCredentials]
 * renders that exact sentence together with the recovery button, so forwarding it here as well
 * showed the user the same line twice with only one of the two rows able to do anything about it.
 * (The previous per-page gates did this too whenever the window was open.)
 *
 * While the school door is shut, two more messages describe an attempt that cannot happen now, and
 * their advice is wrong until 06:00: [AppText.Schedule.NO_CACHE] ("connect to the network") and
 * [AppText.Schedule.CACHE_RETAINED_HINT] ("sync unfinished") both send the user to a door that will
 * not open. Everything else passes through untouched: a storage, native or parse failure is a real
 * problem that the shutdown does not explain, so it must survive.
 */
internal fun scheduleRuntimeMessage(state: ScheduleState): String? {
    val message = state.message?.takeIf { it.isNotBlank() } ?: return null
    if (message == AppText.Schedule.CREDENTIALS_REQUIRED) return null
    if (!state.serviceClosed) return message
    return message.takeUnless {
        it == AppText.Schedule.NO_CACHE || it == AppText.Schedule.CACHE_RETAINED_HINT
    }
}
