package io.github.betterzslf.core.servicehours

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class SchoolServiceHoursTest {
    @Test fun usesFixedUtcPlusEightAcrossMidnightAndBothCutoffs() {
        val cases = mapOf(
            "2026-12-05T14:59:59.999Z" to false,
            "2026-12-05T15:00:00Z" to true,
            "2026-12-05T16:00:00Z" to true,
            "2026-12-05T21:59:59.999Z" to true,
            "2026-12-05T22:00:00Z" to false,
            "2026-12-06T14:59:59.999Z" to false,
            "2026-12-06T15:00:00Z" to true,
        )
        for ((utc, expected) in cases) {
            assertEquals(expected, SchoolServiceHours.isCacheOnly(Instant.parse(utc).toEpochMilliseconds()), utc)
        }
    }
}
