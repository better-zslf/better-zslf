package io.github.betterzslf.feature.content

import io.github.betterzslf.core.model.Session
import io.github.betterzslf.core.servicehours.SchoolServiceHours
import io.github.betterzslf.core.storage.MemoryKeyValueStore
import io.github.betterzslf.core.storage.SessionStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

/**
 * Pinned school-window instants (UTC+08:00 is fixed, so these are independent of the device zone).
 * Every case passes one explicitly: a suite run at 23:30 local must not turn into a refusal, and the
 * closed-window cases must not depend on when CI happens to execute.
 */
private const val OPEN_WINDOW_MILLIS = 1_796_464_800_000L        // 2026-12-05T10:00:00Z = 18:00 school
private const val OPEN_REOPENING_EDGE_MILLIS = 1_796_508_000_000L // 2026-12-05T22:00:00Z = 06:00 school
private const val CLOSED_FIRST_MILLIS = 1_796_482_800_000L       // 2026-12-05T15:00:00Z = 23:00 school
private const val CLOSED_LAST_MILLIS = 1_796_507_999_999L        // 2026-12-05T21:59:59.999Z = 05:59 school

private const val FILES = "https://zslf.zsc.edu.cn/userfiles/"
private fun document(vararg references: String): String =
    references.joinToString("") { "<p>text</p><img alt=\"x\" src=\"$it\">" }

@OptIn(ExperimentalCoroutinesApi::class)
class DocumentImageLoaderTest {
    private fun TestScope.mockEngine(handler: MockRequestHandler) = MockEngine(MockEngineConfig().apply {
        // Share the timeout scheduler so virtual deadlines cannot outrun real engine threads.
        dispatcher = StandardTestDispatcher(testScheduler)
        addHandler(handler)
    })

    /** Open-window loader: construction stays zero-HTTP, but the clock is pinned, never real. */
    private fun loaderAt(client: HttpClient, millis: Long = OPEN_WINDOW_MILLIS) = DocumentImageLoader(client) { millis }

    @Test
    fun thePinnedFixtureInstantsReallySitOnBothSidesOfTheSchoolWindow() {
        assertFalse(SchoolServiceHours.isCacheOnly(OPEN_WINDOW_MILLIS))
        assertFalse(SchoolServiceHours.isCacheOnly(OPEN_REOPENING_EDGE_MILLIS))
        assertTrue(SchoolServiceHours.isCacheOnly(CLOSED_FIRST_MILLIS))
        assertTrue(SchoolServiceHours.isCacheOnly(CLOSED_LAST_MILLIS))
    }

    @Test
    fun constructionHasZeroHttpAndTheRequestCarriesNoOwnerCredentialsOrCookies() = runTest {
        var requests = 0
        val engine = mockEngine { request ->
            requests++
            assertEquals(HttpMethod.Get, request.method)
            assertNull(request.headers[HttpHeaders.Authorization])
            assertNull(request.headers[HttpHeaders.Cookie])
            assertEquals("identity", request.headers[HttpHeaders.AcceptEncoding])
            assertTrue(request.url.toString().startsWith(FILES))
            respond(png(), headers = headersOf(HttpHeaders.SetCookie, "fixture-cookie=secret"))
        }
        // A deliberately credential-bearing owner: nothing of it may reach the derived client.
        val owner = HttpClient(engine) {
            defaultRequest {
                headers.append(HttpHeaders.Authorization, "fixture-school-token")
                headers.append(HttpHeaders.Cookie, "fixture-school-cookie")
            }
        }
        val loader = loaderAt(owner)
        try {
            assertEquals(0, requests)
            val html = document(FILES + "image/a.png")
            val resolved = loader.resolve(html)
            assertEquals(1, requests)
            assertNotEquals(html, resolved)
            assertTrue(resolved.contains("src=\"data:image/png;base64,"))
            // The author's own markup survives; only the src value was replaced.
            assertTrue(resolved.contains("<p>text</p><img alt=\"x\" src=\"data:image/png;base64,"))
        } finally {
            loader.close()
            loader.close()
        }
        // A released page resolves nothing and sends nothing.
        assertEquals(document(FILES + "image/a.png"), loader.resolve(document(FILES + "image/a.png")))
        assertEquals(1, requests)
    }

    @Test
    fun aClosedWindowAtOpenSendsNothingAndReopensAtTheSixOClockEdge() = runTest {
        var requests = 0
        var now = CLOSED_FIRST_MILLIS
        val loader = DocumentImageLoader(HttpClient(mockEngine { requests++; respond(png()) })) { now }
        val html = document(FILES + "image/a.png")
        try {
            for (instant in listOf(CLOSED_FIRST_MILLIS, CLOSED_LAST_MILLIS)) {
                now = instant
                // The document still renders; only the image stays offline.
                assertEquals(html, loader.resolve(html))
            }
            assertEquals(0, requests)
            now = OPEN_REOPENING_EDGE_MILLIS
            assertTrue(loader.resolve(html).contains("data:image/png"))
            assertEquals(1, requests)
            // Back across the boundary the same instance refuses again: no cached permission.
            now = CLOSED_FIRST_MILLIS
            assertEquals(html, loader.resolve(html))
            assertEquals(1, requests)
        } finally {
            loader.close()
        }
    }

    @Test
    fun anAlreadyOpenDocumentCrossingTwentyThreeSendsNoFurtherRequest() = runTest {
        var requests = 0
        // Starts 100 ms before the boundary, closes right after the first image: the pass-level
        // time budget is nowhere near exhausted, so only the per-send check can refuse the rest.
        var now = CLOSED_FIRST_MILLIS - 100
        val loader = DocumentImageLoader(HttpClient(mockEngine {
            requests++
            now = CLOSED_FIRST_MILLIS
            respond(png())
        })) { now }
        val html = document(FILES + "a.png", FILES + "b.png", FILES + "c.png")
        try {
            val resolved = loader.resolve(html)
            assertEquals(1, requests)
            // The first image resolved; the rest of the document survived unchanged.
            assertEquals(1, "data:image/png".toRegex().findAll(resolved).count())
            assertTrue(resolved.contains("src=\"" + FILES + "b.png\""))
            assertTrue(resolved.contains("src=\"" + FILES + "c.png\""))
            // Crossing back out needs a new pass, and that pass still refuses: no cached permission.
            now = CLOSED_FIRST_MILLIS
            assertEquals(html, loader.resolve(html))
            assertEquals(1, requests)
        } finally {
            loader.close()
        }
    }

    @Test
    fun onlyAllowlistedSchoolFileUrlsAreEverRequested() = runTest {
        val requested = mutableListOf<String>()
        val loader = loaderAt(HttpClient(mockEngine { request ->
            requested.add(request.url.toString())
            respond(png())
        }))
        val rejected = listOf(
            "https://evil.invalid/userfiles/a.png",
            "http://zslf.zsc.edu.cn/userfiles/a.png",
            "//evil.invalid/userfiles/a.png",
            "javascript:alert(1)",
            "data:image/png;base64,AAAA",
            "https://zslf.zsc.edu.cn:8443/userfiles/a.png",
            "https://user:pass@zslf.zsc.edu.cn/userfiles/a.png",
            FILES + "a.png?token=fixture",
            FILES + "a.png#fixture",
            FILES + "..%2fa.png",
            FILES + "userfiles/a.png",
            "https://zslf.zsc.edu.cn/other/a.png",
        )
        try {
            val html = document(*rejected.toTypedArray())
            // Nothing allowlisted here, so nothing is fetched and the body is untouched.
            assertEquals(html, loader.resolve(html))
            assertTrue(requested.isEmpty())

            val mixed = document(FILES + "ok.png", "https://evil.invalid/userfiles/b.png")
            val resolved = loader.resolve(mixed)
            assertEquals(listOf(FILES + "ok.png"), requested)
            assertFalse(resolved.contains("src=\"" + FILES + "ok.png\""))
            assertTrue(resolved.contains("src=\"https://evil.invalid/userfiles/b.png\""))
        } finally {
            loader.close()
        }
    }

    @Test
    fun aRedirectIsNeverFollowedAndNeverSamplesTheRedirectTarget() = runTest {
        var requests = 0
        val loader = loaderAt(HttpClient(mockEngine {
            requests++
            respond("fixture-secret", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://evil.invalid/fixture-secret"))
        }))
        val html = document(FILES + "a.png")
        try {
            assertEquals(html, loader.resolve(html))
            // Exactly one request: the hop would have been a second, unapproved URL.
            assertEquals(1, requests)
        } finally {
            loader.close()
        }
    }

    @Test
    fun declaredAndStreamedBytesAreBothHardBoundedAndNonImagesNeverBecomeDataUris() = runTest {
        val payloads = listOf<Pair<String, () -> ByteArray>>(
            "over the per-image cap" to { ByteArray(DocumentImagePolicy.MAX_IMAGE_BYTES + 1) },
            "svg" to { "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".encodeToByteArray() },
            "html" to { "<!doctype html><p>not an image</p>".encodeToByteArray() },
            "empty" to { ByteArray(0) },
        )
        for ((label, body) in payloads) {
            var requests = 0
            val loader = loaderAt(HttpClient(mockEngine { requests++; respond(body()) }))
            val html = document(FILES + "a.png")
            try {
                assertEquals(html, loader.resolve(html), label)
                assertEquals(1, requests, label)
            } finally {
                loader.close()
            }
        }
        // A server-declared length over the cap is refused from the header alone.
        var declaredRequests = 0
        val declared = loaderAt(HttpClient(mockEngine {
            declaredRequests++
            respond(png(), headers = headersOf(HttpHeaders.ContentLength, (DocumentImagePolicy.MAX_IMAGE_BYTES + 1).toString()))
        }))
        val declaredHtml = document(FILES + "a.png")
        try {
            assertEquals(declaredHtml, declared.resolve(declaredHtml))
            assertEquals(1, declaredRequests)
        } finally {
            declared.close()
        }
        // A non-200 and a transport failure are equally local: the body stays as the server sent it.
        for (status in listOf(HttpStatusCode.NotFound, HttpStatusCode.Unauthorized, HttpStatusCode.InternalServerError)) {
            val loader = loaderAt(HttpClient(mockEngine { respond("fixture-secret", status) }))
            val html = document(FILES + "a.png")
            try { assertEquals(html, loader.resolve(html)) } finally { loader.close() }
        }
        // A 401 from a bare image endpoint is not the school session's verdict: the loader never
        // sees SessionStore, so it cannot expire a login the app still holds.
        val sessions = SessionStore(MemoryKeyValueStore()).apply {
            save(Session("fixture-token", buildJsonObject { put("id", "fixture-user-id") }, JsonObject(emptyMap())))
        }
        val before = sessions.session.value
        val unauthorized = loaderAt(HttpClient(mockEngine { respond("fixture-secret", HttpStatusCode.Unauthorized) }))
        try { unauthorized.resolve(document(FILES + "a.png")) } finally { unauthorized.close() }
        assertSame(before, sessions.session.value)
        val timeout = loaderAt(HttpClient(mockEngine { throw HttpRequestTimeoutException(FILES + "a.png", 100) }))
        try { assertEquals(document(FILES + "a.png"), timeout.resolve(document(FILES + "a.png"))) } finally { timeout.close() }
    }

    @Test
    fun imageCountRequestCountAndTotalBytesAreCapped() = runTest {
        var requests = 0
        val loader = loaderAt(HttpClient(mockEngine {
            requests++
            respond(png())
        }))
        try {
            // Repeats of one URL reuse the first data URI and cost one request.
            val repeated = document(FILES + "a.png", FILES + "a.png", FILES + "a.png")
            val resolved = loader.resolve(repeated)
            assertEquals(1, requests)
            assertEquals(3, "data:image/png".toRegex().findAll(resolved).count())

            // Distinct URLs stop at the request cap; the rest are left untouched.
            requests = 0
            val many = document(*(0..5).map { FILES + "n$it.png" }.toTypedArray())
            val capped = loader.resolve(many)
            assertEquals(DocumentImagePolicy.MAX_REQUESTS, requests)
            assertEquals(DocumentImagePolicy.MAX_REQUESTS, "data:image/png".toRegex().findAll(capped).count())
            assertTrue(capped.contains(FILES + "n5.png"))
        } finally {
            loader.close()
        }
    }

    @Test
    fun thePageByteBudgetStopsFurtherFetchesWithoutDroppingTheText() = runTest {
        var requests = 0
        // Each image is half the page budget, so a third distinct one is refused outright.
        val half = DocumentImagePolicy.MAX_TOTAL_BYTES / 2
        val loader = loaderAt(HttpClient(mockEngine { requests++; respond(png(half)) }))
        val html = document(FILES + "a.png", FILES + "b.png", FILES + "c.png")
        try {
            val resolved = loader.resolve(html)
            assertEquals(2, requests)
            assertTrue(resolved.contains("<p>text</p>"))
            assertTrue(resolved.contains("src=\"" + FILES + "c.png\""))
        } finally {
            loader.close()
        }
    }

    @Test
    fun anOversizedDocumentIsNotScannedAndAPassThatRunsOutOfTimeStopsRequesting() = runTest {
        var requests = 0
        val loader = loaderAt(HttpClient(mockEngine { requests++; respond(png()) }))
        try {
            val oversized = "<p>text</p>" + " ".repeat(DocumentImagePolicy.MAX_DOCUMENT_CHARS) + "<img src=\"" + FILES + "a.png\">"
            assertEquals(oversized, loader.resolve(oversized))
            assertEquals(0, requests)
        } finally {
            loader.close()
        }
        // The wall-clock budget is consulted between images: a clock that has moved past it stops.
        var now = OPEN_WINDOW_MILLIS
        var clockedRequests = 0
        val slow = DocumentImageLoader(HttpClient(mockEngine {
            clockedRequests++
            now = OPEN_WINDOW_MILLIS + DocumentImagePolicy.MAX_RESOLVE_MILLIS
            respond(png())
        })) { now }
        val html = document(FILES + "a.png", FILES + "b.png")
        try {
            slow.resolve(html)
            assertEquals(1, clockedRequests)
        } finally {
            slow.close()
        }
        // A clock that jumps backwards is no proof of remaining budget either: stop, never guess.
        var backwards = OPEN_WINDOW_MILLIS
        var backwardsRequests = 0
        val jumping = DocumentImageLoader(HttpClient(mockEngine {
            backwardsRequests++
            backwards = OPEN_WINDOW_MILLIS - 1
            respond(png())
        })) { backwards }
        try {
            jumping.resolve(html)
            assertEquals(1, backwardsRequests)
        } finally {
            jumping.close()
        }
    }

    @Test
    fun callerCancellationStopsThePendingReadWithoutPublishingOrRetrying() = runTest {
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        var requests = 0
        val loader = loaderAt(HttpClient(mockEngine {
            requests++
            entered.complete(Unit)
            try { gate.await(); respond(png()) } finally { stopped.complete(Unit) }
        }))
        try {
            val pending = async { loader.resolve(document(FILES + "a.png")) }
            entered.await(); assertEquals(1, requests)
            pending.cancel(); pending.join(); stopped.await()
            assertTrue(pending.isCancelled)
            // Exactly one attempt: a cancelled read is never retried on the caller's behalf.
            assertEquals(1, requests)
        } finally {
            gate.complete(Unit); loader.close()
        }
    }

}
