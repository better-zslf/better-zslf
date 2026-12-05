package io.github.betterzslf.feature.profile

import io.github.betterzslf.core.model.Session
import io.github.betterzslf.core.servicehours.SchoolServiceHours
import io.github.betterzslf.core.storage.MemoryKeyValueStore
import io.github.betterzslf.core.storage.SessionStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

/**
 * Fixture seam (disclosed): local byte-equal copies of the shared fixtureSession and of the domain
 * test's profilePngHeader/profileJpegHeader — internal helpers are module-scoped, so this module's
 * tests carry their own copies instead of importing them across the module boundary.
 */
private fun fixtureSession(token: String = "fixture-token") = Session(
    token = token,
    userInfo = buildJsonObject { put("id", "fixture-user-id") },
    deptInfo = JsonObject(emptyMap()),
    mapToken = "fixture-map-token",
    mapWebType = "1",
)

/** Synthetic headers test the predecode gate only, not a successful PNG/JPEG render. */
private fun profilePngHeader(width: Int = 64, height: Int = 64): ByteArray = ByteArray(33).apply {
    val magic = intArrayOf(137, 80, 78, 71, 13, 10, 26, 10)
    for (index in magic.indices) this[index] = magic[index].toByte()
    this[11] = 13
    for ((index, char) in "IHDR".withIndex()) this[12 + index] = char.code.toByte()
    fun integer(offset: Int, number: Int) { for (index in 0..3) this[offset + index] = (number ushr (24 - index * 8)).toByte() }
    integer(16, width); integer(20, height); this[24] = 8; this[25] = 6
}

private fun profileJpegHeader(width: Int = 64, height: Int = 64): ByteArray = intArrayOf(
    255, 216, 255, 192, 0, 11, 8, height ushr 8, height and 255, width ushr 8, width and 255, 1, 1, 17, 0,
).map { it.toByte() }.toByteArray()

/**
 * Pinned school-window instants (UTC+08:00 is fixed, so these are independent of the device zone).
 * Every fixture below passes one explicitly: a suite run at 23:30 local must not turn into a
 * cache-only refusal, and the closed-window case must not depend on when CI happens to execute.
 */
private const val OPEN_WINDOW_MILLIS = 1_796_464_800_000L        // 2026-12-05T10:00:00Z = 18:00 school
private const val OPEN_REOPENING_EDGE_MILLIS = 1_796_508_000_000L // 2026-12-05T22:00:00Z = 06:00 school
private const val CLOSED_FIRST_MILLIS = 1_796_482_800_000L       // 2026-12-05T15:00:00Z = 23:00 school
private const val CLOSED_LAST_MILLIS = 1_796_507_999_999L        // 2026-12-05T21:59:59.999Z = 05:59 school

@OptIn(ExperimentalCoroutinesApi::class)
class AvatarByteRepositoryTest {
    private val resource = ProfilePhotoMetadata.Resource(AvatarImagePolicy.filesBaseUrl + "image/fixture.png")
    private fun issue(result: AvatarLoadResult, expected: AvatarIssue) = assertEquals(expected, assertIs<AvatarLoadResult.Failed>(result).issue)

    /** Open-window repository: construction stays zero-HTTP, but the clock is pinned, never real. */
    private fun repositoryAt(client: HttpClient, millis: Long = OPEN_WINDOW_MILLIS) = AvatarByteRepository(client) { millis }

    @Test
    fun thePinnedFixtureInstantsReallySitOnBothSidesOfTheSchoolWindow() {
        assertFalse(SchoolServiceHours.isCacheOnly(OPEN_WINDOW_MILLIS))
        assertFalse(SchoolServiceHours.isCacheOnly(OPEN_REOPENING_EDGE_MILLIS))
        assertTrue(SchoolServiceHours.isCacheOnly(CLOSED_FIRST_MILLIS))
        assertTrue(SchoolServiceHours.isCacheOnly(CLOSED_LAST_MILLIS))
    }

    @Test
    fun constructionHasZeroHttpAndOnlyValidatedBytesLeaveThePublicClientWithoutOwnerHeaders() = runTest {
        var requests = 0
        val engine = MockEngine { request ->
            requests++; assertEquals(HttpMethod.Get, request.method)
            assertNull(request.headers[HttpHeaders.Authorization]); assertNull(request.headers[HttpHeaders.Cookie])
            assertEquals("identity", request.headers[HttpHeaders.AcceptEncoding])
            respond(profilePngHeader(), headers = headersOf(HttpHeaders.SetCookie, "fixture-cookie=secret"))
        }
        val owner = HttpClient(engine) { defaultRequest { headers.append(HttpHeaders.Authorization, "fixture-school-secret"); headers.append(HttpHeaders.Cookie, "fixture-school-cookie") } }
        val repository = repositoryAt(owner)
        try {
            assertEquals(0, requests)
            for (attempt in 0..1) {
                val image = assertIs<AvatarLoadResult.Image>(repository.load(resource)).image
                assertEquals(64, image.width); assertEquals(AvatarFormat.PNG, image.format)
                assertFalse(image.toString().contains("fixture")); assertFalse(resource.toString().contains(resource.url))
                image.clear(); assertTrue(image.encoded.all { it == 0.toByte() })
            }
            assertEquals(2, requests)
        } finally { repository.close(); repository.close() }
        issue(repository.load(resource), AvatarIssue.CLOSED); assertEquals(2, requests)
    }

    @Test
    fun wrongOriginAndAbsoluteOrDoublePrefixedResourcesAreLocalFailures() = runTest {
        var requests = 0
        val repository = repositoryAt(HttpClient(MockEngine { requests++; error("No HTTP expected") }))
        try {
            for (url in listOf("https://evil.invalid/a.png", AvatarImagePolicy.filesBaseUrl + "userfiles/a.png", AvatarImagePolicy.filesBaseUrl + "a.png?secret=fixture", AvatarImagePolicy.filesBaseUrl + "../a.png")) {
                issue(repository.load(ProfilePhotoMetadata.Resource(url)), AvatarIssue.UNSUPPORTED_PATH)
            }
            assertEquals(0, requests)
        } finally { repository.close() }
    }

    @Test
    fun redirectsNeverFollowAnd401NeverInvalidatesTheSchoolSession() = runTest {
        val sessions = SessionStore(MemoryKeyValueStore()).apply { save(fixtureSession()) }
        val before = sessions.session.value
        for (status in listOf(HttpStatusCode.Found, HttpStatusCode.Unauthorized, HttpStatusCode.InternalServerError)) {
            var requests = 0
            val repository = repositoryAt(HttpClient(MockEngine { request ->
                requests++; assertNull(request.headers[HttpHeaders.Authorization]); assertNull(request.headers[HttpHeaders.Cookie])
                respond("fixture-secret", status, headersOf(HttpHeaders.Location, "https://evil.invalid/fixture-secret"))
            }))
            try {
                val result = repository.load(resource)
                issue(result, if (status.value in 300..399) AvatarIssue.REDIRECT else AvatarIssue.HTTP)
                assertEquals(1, requests); assertSame(before, sessions.session.value)
                assertFalse(result.toString().contains("fixture-secret"))
            } finally { repository.close() }
        }
    }

    @Test
    fun contentLengthAndStreamingBytesAreBothHardBoundedAtOneMiB() = runTest {
        val declared = repositoryAt(HttpClient(MockEngine { respond(profilePngHeader(), headers = headersOf(HttpHeaders.ContentLength, (AvatarImagePolicy.MAX_BYTES + 1).toString())) }))
        try { issue(declared.load(resource), AvatarIssue.TOO_LARGE) } finally { declared.close() }
        val streaming = repositoryAt(HttpClient(MockEngine { respond(ByteArray(AvatarImagePolicy.MAX_BYTES + 1)) }))
        try { issue(streaming.load(resource), AvatarIssue.TOO_LARGE) } finally { streaming.close() }
        val malformed = repositoryAt(HttpClient(MockEngine { respond(profilePngHeader(), headers = headersOf(HttpHeaders.ContentLength, "fixture-secret")) }))
        try { issue(malformed.load(resource), AvatarIssue.MALFORMED_IMAGE) } finally { malformed.close() }
    }

    @Test
    fun unsupportedFormatDimensionsAndTimeoutDoNotBecomeSuccessfulImages() = runTest {
        val cases = listOf("RIFFxxxxWEBP".encodeToByteArray() to AvatarIssue.UNSUPPORTED_FORMAT,
            profilePngHeader(4096, 4096) to AvatarIssue.DIMENSIONS, profileJpegHeader().copyOf(8) to AvatarIssue.MALFORMED_IMAGE)
        for ((bytes, expected) in cases) {
            val repository = repositoryAt(HttpClient(MockEngine { respond(bytes) }))
            try { issue(repository.load(resource), expected) } finally { repository.close() }
        }
        val timeout = repositoryAt(HttpClient(MockEngine { throw HttpRequestTimeoutException("https://fixture.invalid/fixture-secret", 100) }))
        try { issue(timeout.load(resource), AvatarIssue.TIMEOUT) } finally { timeout.close() }
        val network = repositoryAt(HttpClient(MockEngine { error("fixture-secret") }))
        try { issue(network.load(resource), AvatarIssue.NETWORK) } finally { network.close() }
    }

    @Test
    fun callerCancellationStopsThePendingReadWithoutAnAutomaticRetry() = runTest {
        var requests = 0
        val gate = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val repository = repositoryAt(HttpClient(MockEngine {
            requests++
            entered.complete(Unit)
            try { gate.await(); respond(profilePngHeader()) }
            finally { stopped.complete(Unit) }
        }))
        try {
            val pending = async { repository.load(resource) }
            // MockEngine may use another dispatcher: runCurrent() alone does not start its handler.
            entered.await(); assertEquals(1, requests)
            pending.cancel(); pending.join(); stopped.await()
            assertTrue(pending.isCancelled)
            assertEquals(1, requests)
        } finally { gate.complete(Unit); repository.close() }
    }

    @Test
    fun closedSchoolWindowIsALocalRefusalThatSendsNoRequestAndFollowsTheInjectedClock() = runTest {
        var requests = 0
        // Mutable clock: one repository must re-decide per load, not cache the first answer.
        var now = CLOSED_FIRST_MILLIS
        val repository = AvatarByteRepository(HttpClient(MockEngine { requests++; respond(profilePngHeader()) })) { now }
        try {
            for (instant in listOf(CLOSED_FIRST_MILLIS, CLOSED_LAST_MILLIS)) {
                now = instant
                issue(repository.load(resource), AvatarIssue.MAINTENANCE)
            }
            assertEquals(0, requests)
            // Crossing 06:00 school time reopens the same instance without a rebuild.
            now = OPEN_REOPENING_EDGE_MILLIS
            assertIs<AvatarLoadResult.Image>(repository.load(resource))
            assertEquals(1, requests)
            // And a later load the same session that crosses back must refuse again.
            now = CLOSED_FIRST_MILLIS
            issue(repository.load(resource), AvatarIssue.MAINTENANCE)
            assertEquals(1, requests)
        } finally { repository.close() }
    }

    @Test
    fun closedWindowIsCheckedAfterCloseAndPathButBeforeAnyHttp() = runTest {
        var requests = 0
        val repository = repositoryAt(HttpClient(MockEngine { requests++; respond(profilePngHeader()) }), CLOSED_FIRST_MILLIS)
        try {
            // Closed beats maintenance: a released page reports its own end, not a school window.
            repository.close()
            issue(repository.load(resource), AvatarIssue.CLOSED)
            assertEquals(0, requests)
        } finally { repository.close() }
        val foreign = repositoryAt(HttpClient(MockEngine { requests++; error("No HTTP expected") }), CLOSED_LAST_MILLIS)
        try {
            issue(foreign.load(ProfilePhotoMetadata.Resource("https://evil.invalid/a.png")), AvatarIssue.UNSUPPORTED_PATH)
            assertEquals(0, requests)
        } finally { foreign.close() }
    }

    @Test
    fun maintenanceCarriesTheSharedCacheOnlyCopyAndClaimsNoFailedAttempt() {
        val message = avatarIssueMessage(AvatarIssue.MAINTENANCE)
        assertTrue(message.isNotBlank())
        for (marker in listOf("fixture", "://", "404")) assertFalse(message.contains(marker, ignoreCase = true))
        // Distinct from a real transport failure: this refusal never reached the server.
        assertNotEquals(avatarIssueMessage(AvatarIssue.NETWORK), message)
        assertNotEquals(avatarIssueMessage(AvatarIssue.HTTP), message)
    }
}
