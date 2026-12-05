package io.github.betterzslf.core.net

import io.github.betterzslf.core.result.ApiError
import io.github.betterzslf.core.result.ApiResult
import io.github.betterzslf.core.storage.SessionStore
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*
import kotlin.time.Instant

class CampusServiceHoursTest {
    private val closes = Instant.parse("2026-12-05T15:00:00Z").toEpochMilliseconds()
    private val reopens = Instant.parse("2026-12-05T22:00:00Z").toEpochMilliseconds()

    @Test fun campusReadsAndWritesNeverReachTheEngineDuringTheWindow() = runTest {
        var now = closes - 1
        val paths = mutableListOf<String>()
        val fixture = CoreApiTestFixture(MockEngine { request ->
            paths += request.url.encodedPath
            respond("""{"code":200,"data":{}}""")
        }, nowMillis = { now })
        try {
            val binding = assertNotNull(fixture.api.captureSessionBinding())
            val saved = fixture.storage.get(SessionStore.STORAGE_KEY)
            val revision = fixture.sessions.revision.value
            assertIs<ApiResult.Success<*>>(fixture.api.execute(ApiEndpoint.USER_INFO, expectedSession = binding))
            for (night in listOf(closes, closes + 3_600_000, reopens - 1)) {
                now = night
                assertEquals(ApiResult.Failure(ApiError.Maintenance), fixture.api.execute(ApiEndpoint.USER_INFO, expectedSession = binding))
                assertEquals(ApiResult.Failure(ApiError.Maintenance), fixture.api.execute(ApiEndpoint.CHECK_VERSION))
                assertEquals(ApiResult.Failure(ApiError.Maintenance), fixture.api.execute(ApiEndpoint.RUN_ADD_TRACK,
                    body = buildJsonObject { put("trid", "fixture-track") }, expectedSession = binding))
                assertEquals(ApiResult.Failure(ApiError.Maintenance), fixture.api.upload(UploadFile("fixture.png", byteArrayOf(1)), "fixture"))
            }
            assertEquals(listOf(ApiEndpoint.USER_INFO.path), paths)
            assertTrue(fixture.api.isBindingCurrent(binding))
            assertEquals(revision, fixture.sessions.revision.value)
            assertEquals(saved, fixture.storage.get(SessionStore.STORAGE_KEY))
            now = reopens
            assertIs<ApiResult.Success<*>>(fixture.api.execute(ApiEndpoint.USER_INFO, expectedSession = binding))
            assertEquals(listOf(ApiEndpoint.USER_INFO.path, ApiEndpoint.USER_INFO.path), paths)
        } finally { fixture.close() }
    }

    @Test fun transportRechecksTimeWhenRequestPassedPreflightBeforeCutoff() = runTest {
        var clockReads = 0
        var requests = 0
        val fixture = CoreApiTestFixture(MockEngine { requests++; respond("""{"code":200,"data":{}}""") },
            nowMillis = { if (clockReads++ == 0) closes - 1 else closes })
        try {
            assertEquals(ApiResult.Failure(ApiError.Maintenance), fixture.api.execute(ApiEndpoint.USER_INFO))
            assertEquals(0, requests)
        } finally { fixture.close() }
    }

    @Test fun manualLoginIsRefusedLocallyAndRefreshesNormallyAfterSix() = runTest {
        var now = closes
        var requests = 0
        val fixture = CoreApiTestFixture(MockEngine {
            requests++
            respond("""{"code":200,"data":{"accessToken":"fixture-day-token","userInfo":{"id":"fixture-owner"},"deptInfo":{}}}""")
        }, authenticated = false, nowMillis = { now })
        try {
            val nightAttempt = fixture.api.captureLoginAttempt()
            assertTrue(fixture.api.claimLoginAttempt(nightAttempt))
            assertEquals(ApiLoginOutcome.Rejected(ApiLoginIssue.MAINTENANCE),
                fixture.api.executeLogin(nightAttempt, "fixture-account", "fixture-password", rememberLogin = true))
            assertEquals(0, requests)
            assertNull(fixture.sessions.session.value)
            assertFalse(fixture.sessions.remembersLogin.value)
            now = reopens
            val dayAttempt = fixture.api.captureLoginAttempt()
            assertTrue(fixture.api.claimLoginAttempt(dayAttempt))
            assertEquals(ApiLoginOutcome.Accepted,
                fixture.api.executeLogin(dayAttempt, "fixture-account", "fixture-password", rememberLogin = true))
            assertEquals(1, requests)
        } finally { fixture.close() }
    }
}
