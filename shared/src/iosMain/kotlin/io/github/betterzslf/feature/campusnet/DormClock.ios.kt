package io.github.betterzslf.feature.campusnet

import kotlinx.datetime.TimeZone
import kotlinx.datetime.offsetAt
import kotlin.time.Clock

actual fun currentEpochMillis(): Long = Clock.System.now().toEpochMilliseconds()

actual fun localOffsetMinutes(): Int =
    TimeZone.currentSystemDefault().offsetAt(Clock.System.now()).totalSeconds / 60
