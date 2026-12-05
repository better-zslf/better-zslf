package io.github.betterzslf.feature.schedule

data class AcademicIdentity(val account: String, val displayName: String = "") {
    override fun toString(): String = "AcademicIdentity(redacted)"
}

/** Fixed, non-server-controlled messages; no account, password, cookies, URL query or response body in errors. */
class AcademicSessionExpiredException : Exception("Academic session expired")
class AcademicAuthenticationException : Exception("Academic authentication failed")
class AcademicProtocolException : Exception("Academic response could not be validated")
class AcademicNetworkException : Exception("Academic request failed")

/**
 * The academic service is inside its fixed nightly closed window (23:00–06:00 UTC+8).
 *
 * A distinct type on purpose: this is not a rejected credential, not an expired session and not a
 * network fault. Nothing was sent, so callers must keep the retained session and the cached
 * timetable, must never ask the user to re-enter a password, and must not spend the day's single
 * automatic attempt on a window that will reopen by itself.
 */
class AcademicMaintenanceException : Exception("Academic service is closed for the night")

interface AcademicSource {
    suspend fun authenticate(account: String, password: String): AcademicIdentity
    suspend fun terms(): List<ScheduleTerm>
    suspend fun fetch(term: ScheduleTerm): ScheduleSnapshot
    fun close()
}
