package io.github.betterzslf.ui.schedule

import io.github.betterzslf.core.text.AppText
import io.github.betterzslf.feature.schedule.runtime.ScheduleState

/**
 * The one sentence the root timetable owes a user who has no cache, or null when a status row
 * already says it.
 *
 * This exists because the page used to say it twice. `scheduleRuntimeMessage` renders any runtime
 * message as a row, and the no-cache body then printed [AppText.Schedule.NO_CACHE] as a banner on
 * top -- so a failed sync produced the same sentence in two places, and a closed window produced a
 * "connect to the network" banner directly under a "the school is shut until 06:00" row. Two
 * sentences about one situation is the contradiction; the fix is that this body yields.
 *
 * The precedence matches the status rows exactly:
 * 1. A cached board is never "no cache", whatever else is set.
 * 2. The shutdown speaks for itself (its row carries the reopening time).
 * 3. Any runtime message is already rendered as its own row.
 * 4. A rejected password has its own row with the recovery action.
 * 5. Otherwise this is the only voice left, so it states the plain no-cache advice.
 */
internal fun scheduleNoCacheNotice(state: ScheduleState): String? = when {
    state.snapshot != null -> null
    state.serviceClosed -> null
    state.message?.isNotBlank() == true -> null
    state.needsCredentials -> null
    else -> AppText.Schedule.NO_CACHE
}
