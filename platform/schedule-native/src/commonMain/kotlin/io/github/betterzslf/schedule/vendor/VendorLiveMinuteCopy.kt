package io.github.betterzslf.schedule.vendor

import io.github.betterzslf.core.text.AppText.Schedule
import io.github.betterzslf.feature.schedule.ScheduleLivePhase
import io.github.betterzslf.feature.schedule.ScheduleLiveState
import io.github.betterzslf.feature.schedule.scheduleLiveChip
import io.github.betterzslf.feature.schedule.scheduleLiveMinutes

/** The expanded card and the capsule are posted from the same clock sample and phase. */
internal class VendorLiveMinuteCopy(val status: String, val chip: String, val deadlineAtMillis: Long)

internal fun ScheduleLiveState.vendorMinuteCopy(nowMillis: Long): VendorLiveMinuteCopy? {
    val deadline = when (phase) {
        ScheduleLivePhase.NONE -> return null
        ScheduleLivePhase.IN_CLASS -> endsAtMillis
        ScheduleLivePhase.BEFORE_NEXT -> startsAtMillis
    }
    if (deadline <= nowMillis) return null
    val minutes = scheduleLiveMinutes(deadline - nowMillis)
    val status = if (phase == ScheduleLivePhase.IN_CLASS) Schedule.liveRemaining(minutes) else Schedule.liveStartsIn(minutes)
    return VendorLiveMinuteCopy(status, scheduleLiveChip(minutes), deadline)
}
