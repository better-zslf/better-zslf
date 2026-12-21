package io.github.betterzslf.core.net

import io.github.betterzslf.core.result.ApiError
import io.github.betterzslf.core.result.ApiResult
import io.github.betterzslf.core.storage.SessionStore
import io.github.betterzslf.feature.runui.ApiRunReadSource
import io.github.betterzslf.feature.runui.RunReadIssue
import io.github.betterzslf.feature.runui.RunReadOutcome
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Cross-module checks for the repository facade. The transport response and session-epoch matrix
 * lives in core/network-session; this suite exercises the contracts that can change at wiring.
 */
class RepositoryApiClientIntegrationTest {
    @Test
    fun routesBothBasesAndUsesBareAuthorization() = runTest {
        val requests = mutableListOf<String>()
        val fixture = ApiTestFixture(MockEngine { request ->
            requests += request.url.host + request.url.encodedPath
            assertEquals("fixture-token", request.headers[HttpHeaders.Authorization])
            assertEquals(HttpMethod.Post, request.method)
            val data = if (request.url.encodedPath == "/run/errand/getErrandDetail")
                """{"errandDetail":{"errandId":"fixture-errand","errandScheduleId":"fixture-schedule","geoCoorList":[[110.0,20.0]]}}""" else "{}"
            respond("""{"code":200,"data":$data,"message":"ok","success":false}""")
        })
        try {
            assertIs<ApiResult.Success<*>>(fixture.repositories.profile.photo())
            assertIs<RunReadOutcome.Success<*>>(assertNotNull(ApiRunReadSource.capture(fixture.api))
                .detail("fixture-errand", "fixture-user-id", "fixture-schedule"))
            assertEquals(listOf(
                "app.fixture.invalid/app/appUser/getUserPhotoURL",
                "run.fixture.invalid/run/errand/getErrandDetail",
            ), requests)
        } finally { fixture.close() }
    }

    @Test
    fun publicVersionIsGetAndNeverSendsAnExistingToken() = runTest {
        val fixture = ApiTestFixture(MockEngine { request ->
            assertEquals("/app/checkVersion", request.url.encodedPath)
            assertEquals(HttpMethod.Get, request.method)
            assertNull(request.headers[HttpHeaders.Authorization])
            respond("{\"code\":200,\"data\":{\"version\":\"1.0.79\"}}")
        })
        try { assertIs<ApiResult.Success<*>>(fixture.repositories.updates.check()) }
        finally { fixture.close() }
    }

    @Test
    fun missingSessionPreventsProtectedNetworkCalls() = runTest {
        var calls = 0
        val fixture = ApiTestFixture(MockEngine { calls++; error("Protected request should stay local") }, authenticated = false)
        try {
            assertIs<ApiError.Authentication>(assertIs<ApiResult.Failure>(fixture.repositories.profile.userInfo()).error)
            assertEquals(0, calls)
        } finally { fixture.close() }
    }

    @Test
    fun http401ClearsPersistentAndObservableSessionBeforeReturning() = runTest {
        val fixture = ApiTestFixture(MockEngine { respond("", HttpStatusCode.Unauthorized) })
        try {
            val result = fixture.repositories.profile.userInfo()
            assertIs<ApiError.Authentication>(assertIs<ApiResult.Failure>(result).error)
            assertNull(fixture.sessions.session.value)
            assertNull(fixture.storage.get(SessionStore.STORAGE_KEY))
            assertNull(SessionStore(fixture.storage).session.value)
        } finally { fixture.close() }
    }

    @Test
    fun validatesParameterLocationAndMissingIdsBeforeAnyRequest() = runTest {
        var calls = 0
        val fixture = ApiTestFixture(MockEngine { calls++; error("Invalid input should stay local") })
        try {
            val failures = listOf(
                fixture.repositories.run.addTrack(JsonObject(emptyMap())),
                fixture.api.execute(ApiEndpoint.RUN_SYNC, query = queryParameters("trid" to "task")),
                fixture.api.execute(ApiEndpoint.RESET_PASSWORD, body = queryParameters("userId" to "fixture")),
                fixture.api.execute(ApiEndpoint.UPLOAD),
            )
            failures.forEach { assertIs<ApiError.Validation>(assertIs<ApiResult.Failure>(it).error) }
            assertEquals(RunReadIssue.VALIDATION, assertIs<RunReadOutcome.Failure>(
                assertNotNull(ApiRunReadSource.capture(fixture.api)).tasks("")).issue)
            assertEquals(0, calls)
        } finally { fixture.close() }
    }
}
