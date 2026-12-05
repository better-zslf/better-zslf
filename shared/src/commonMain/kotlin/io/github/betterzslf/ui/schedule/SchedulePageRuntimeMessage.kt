package io.github.betterzslf.ui.schedule

import io.github.betterzslf.core.text.AppText
import io.github.betterzslf.feature.schedule.runtime.ScheduleState

/**
 * The runtime messages a secondary page may still print as a generic warning row.
 *
 * The reusable timetable module has its own copy of this rule (`scheduleRuntimeMessage`) because a
 * module boundary -- not a design decision -- separates them. Both answer the same questions, and
 * both are pinned by tests:
 *
 * 1. While the school door is shut, [AppText.Schedule.NO_CACHE] and
 *    [AppText.Schedule.CACHE_RETAINED_HINT] are advice the user cannot follow: nothing will be sent
 *    until 06:00, and the page's own shutdown row already states the closing time, so these two
 *    would contradict it.
 * 2. Everything else -- storage, native, unbind, invalid periods, partial parse -- is a genuine
 *    failure that a night outage does not explain, and must survive.
 *
 * [credentialsRowShown] is not cosmetic. [AppText.Schedule.CREDENTIALS_REQUIRED] is the one message
 * that names a recovery the user owns, so it must appear exactly once: pages that render the
 * dedicated credential row (which also carries the update button) suppress the message form, and
 * pages that do not must let it through. Dropping it unconditionally is how a rejected password
 * would become invisible on a page that never had a row for it.
 */
internal fun schedulePageRuntimeMessage(state: ScheduleState, credentialsRowShown: Boolean): String? {
    val message = state.message?.takeIf { it.isNotBlank() } ?: return null
    if (credentialsRowShown && message == AppText.Schedule.CREDENTIALS_REQUIRED) return null
    if (!state.serviceClosed) return message
    return message.takeUnless {
        it == AppText.Schedule.NO_CACHE || it == AppText.Schedule.CACHE_RETAINED_HINT
    }
}
