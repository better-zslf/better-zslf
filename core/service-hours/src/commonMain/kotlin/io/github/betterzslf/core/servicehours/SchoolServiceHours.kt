package io.github.betterzslf.core.servicehours

import kotlin.time.Clock

/** The two school backends close nightly. The offset is fixed, independent of the device zone. */
object SchoolServiceHours {
    private const val HOUR_MS = 3_600_000L
    private const val DAY_MS = 24 * HOUR_MS

    /** 23:00 inclusive to 06:00 exclusive, UTC+08:00. */
    fun isCacheOnly(epochMillis: Long = Clock.System.now().toEpochMilliseconds()): Boolean {
        val schoolMillis = (epochMillis.mod(DAY_MS) + 8 * HOUR_MS) % DAY_MS
        return schoolMillis >= 23 * HOUR_MS || schoolMillis < 6 * HOUR_MS
    }
}
