package io.github.betterzslf.feature.schedule

import io.ktor.client.HttpClient

/** The supplied fresh client belongs exclusively to this source; no automatic reauthentication is performed. */
fun createAcademicSource(client: HttpClient): AcademicSource = KtorAcademicSource(client)

/**
 * Test-only seam for the nightly closed-window policy.
 *
 * The public factory and opt-in live probe continue to use the system clock.
 */
internal fun createAcademicSourceAt(client: HttpClient, nowMillis: () -> Long): AcademicSource =
    KtorAcademicSource(client, nowMillis)
