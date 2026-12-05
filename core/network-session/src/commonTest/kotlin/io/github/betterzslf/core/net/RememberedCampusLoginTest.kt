package io.github.betterzslf.core.net

import io.github.betterzslf.core.model.Session
import io.github.betterzslf.core.result.ApiError
import io.github.betterzslf.core.result.ApiResult
import io.github.betterzslf.core.storage.KeyValueStore
import io.github.betterzslf.core.storage.MemoryKeyValueStore
import io.github.betterzslf.core.storage.SessionStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The remembered campus login is one optional pair inside the existing single session record:
 * `executeLogin(rememberLogin = true)` writes it only after an accepted login that carried a
 * stable owner, `loginWithRememberedCredentials()` spends it at most once per signed-out epoch,
 * and only a known refusal (AUTHENTICATION/BUSINESS) discards it. Everything here is synthetic
 * MockEngine answers over a MemoryKeyValueStore, with an unrelated academic slot proving the pair
 * never disturbs a neighbouring key. On-disk field names are deliberately not asserted; only
 * behaviour across a fresh SessionStore + ApiClient (a restart) is.
 */
class RememberedCampusLoginTest {
    @Test
    fun skippedRestoresDoNotConsumeTheAutomaticAttemptOrForgetThePair() = runTest {
        val closes = Instant.parse("2026-12-05T15:00:00Z").toEpochMilliseconds()
        val reopens = Instant.parse("2026-12-05T22:00:00Z").toEpochMilliseconds()
        for (crossesCutoff in listOf(false, true)) {
            val storage = rememberedSignedOutStorage()
            val saved = storage.get(SessionStore.STORAGE_KEY)
            var now = closes
            var reads = 0
            var requests = 0
            val rig = RememberedRig(MockEngine { requests++; respond(loginBody(TOKEN)) }, storage, nowMillis = {
                // Simulate entering before 23:00, then reaching the Ktor send hook at the cutoff.
                if (crossesCutoff && reads++ < 2) closes - 1 else now
            })
            try {
                repeat(2) {
                    assertEquals(ApiLoginOutcome.Rejected(ApiLoginIssue.MAINTENANCE), rig.api.loginWithRememberedCredentials())
                }
                assertEquals(0, requests)
                assertEquals(saved, storage.get(SessionStore.STORAGE_KEY))
                assertNull(rig.sessions.session.value)
                assertTrue(rig.sessions.remembersLogin.value)
                now = reopens
                assertEquals(ApiLoginOutcome.Accepted, rig.api.loginWithRememberedCredentials())
                assertEquals(1, requests)
                assertEquals(TOKEN, rig.sessions.session.value?.token)
                assertEquals(ACADEMIC_VALUE, storage.get(ACADEMIC_KEY))
            } finally { rig.close() }
        }
    }

    @Test
    fun aRememberedPairIsWrittenOnlyAfterAnAcceptedLoginAndSharesTheSessionRecord() = runTest {
        var requests = 0
        val keys = mutableSetOf<String>()
        val storage = RecordingStore(newTestStorage(), keys)
        val rig = RememberedRig(MockEngine { request ->
            requests++
            assertEquals(ACCOUNT, request.url.parameters["username"])
            assertEquals(PASSWORD, request.url.parameters["password"])
            assertNull(request.headers[HttpHeaders.Authorization])
            respond(loginBody(TOKEN))
        }, storage)
        try {
            assertFalse(rig.sessions.remembersLogin.value)
            assertNull(rig.sessions.session.value)
            rig.rememberOnce(TOKEN)
            assertEquals(1, requests)

            // One record carries the token and the remembered pair; no second slot was introduced.
            val record = assertNotNull(storage.get(SessionStore.STORAGE_KEY))
            assertTrue(record.contains(PASSWORD))
            assertEquals(setOf(SessionStore.STORAGE_KEY), keys)
            assertEquals(ACADEMIC_VALUE, storage.get(ACADEMIC_KEY))

            // No raw Session field carries a credential or the account name.
            val session = assertNotNull(rig.sessions.session.value)
            assertEquals(OWNER, session.userId)
            assertFalse(session.userInfo.containsKey("username"))
            assertFalse(session.userInfo.containsKey("password"))
            assertFalse(session.deptInfo.containsKey("password"))
            assertFalse(session.toString().contains(TOKEN))
            assertFalse(session.toString().contains(OWNER))
        } finally { rig.close() }

        // Restart: token and remembered flag restore together from that single record.
        val restarted = RememberedRig(MockEngine { error("A restored session needs no request") }, storage)
        try {
            assertEquals(TOKEN, restarted.sessions.session.value?.token)
            assertTrue(restarted.sessions.remembersLogin.value)
            assertEquals(ACADEMIC_VALUE, restarted.storage.get(ACADEMIC_KEY))
        } finally { restarted.close() }
    }

    @Test
    fun rejectedOrOwnerlessLoginsNeverWriteARememberedPair() = runTest {
        // A granted response without a stable owner cannot be remembered.
        var requests = 0
        val ownerless = RememberedRig(MockEngine { requests++; respond(loginBody(TOKEN, owner = null)) }, newTestStorage())
        try {
            val attempt = ownerless.api.captureLoginAttempt()
            assertTrue(ownerless.api.claimLoginAttempt(attempt))
            assertEquals(
                ApiLoginIssue.MALFORMED,
                assertIs<ApiLoginOutcome.Unknown>(
                    ownerless.api.executeLogin(attempt, ACCOUNT, PASSWORD, rememberLogin = true),
                ).issue,
            )
            assertNull(ownerless.sessions.session.value)
            assertFalse(ownerless.sessions.remembersLogin.value)
            assertNull(ownerless.storage.get(SessionStore.STORAGE_KEY))
        } finally { ownerless.close() }

        // Known refusals of a remembering submit store nothing either.
        for (engine in listOf(
            MockEngine { respond("{\"code\":400,\"data\":\"\",\"message\":\"fixture refusal\"}") },
            MockEngine { respond("", HttpStatusCode.Unauthorized) },
        )) {
            val rig = RememberedRig(engine, newTestStorage())
            try {
                val attempt = rig.api.captureLoginAttempt()
                assertTrue(rig.api.claimLoginAttempt(attempt))
                assertIs<ApiLoginOutcome.Rejected>(rig.api.executeLogin(attempt, ACCOUNT, PASSWORD, rememberLogin = true))
                assertNull(rig.sessions.session.value)
                assertFalse(rig.sessions.remembersLogin.value)
                assertNull(rig.storage.get(SessionStore.STORAGE_KEY))
                assertEquals(ACADEMIC_VALUE, rig.storage.get(ACADEMIC_KEY))
            } finally { rig.close() }
        }
        assertEquals(1, requests)
    }

    @Test
    fun loginWithoutRememberingStoresNoCredentialsAndDropsAnOlderPair() = runTest {
        val storage = newTestStorage()
        var granted = TOKEN
        val rig = RememberedRig(MockEngine { respond(loginBody(granted)) }, storage)
        try {
            // A plain login must not leave the credentials in the record.
            rig.plainLogin(TOKEN)
            assertFalse(rig.sessions.remembersLogin.value)
            val record = assertNotNull(storage.get(SessionStore.STORAGE_KEY))
            assertFalse(record.contains(ACCOUNT))
            assertFalse(record.contains(PASSWORD))
            assertEquals(ACADEMIC_VALUE, storage.get(ACADEMIC_KEY))
        } finally { rig.close() }

        // A remembering login, then a plain login for the same owner: the older pair cannot survive.
        val reopening = RememberedRig(MockEngine { respond(loginBody(granted)) }, storage)
        try {
            assertEquals(TOKEN, reopening.sessions.session.value?.token)
            granted = "remembered-again-token"
            reopening.rememberOnce("remembered-again-token")
            assertTrue(assertNotNull(storage.get(SessionStore.STORAGE_KEY)).contains(PASSWORD))
            granted = "plain-token"
            reopening.plainLogin("plain-token")
            assertFalse(reopening.sessions.remembersLogin.value)
            assertEquals("plain-token", reopening.sessions.session.value?.token)
            assertFalse(assertNotNull(storage.get(SessionStore.STORAGE_KEY)).contains(PASSWORD))
        } finally { reopening.close() }

        val restarted = RememberedRig(MockEngine { error("A restored session needs no request") }, storage)
        try {
            assertEquals("plain-token", restarted.sessions.session.value?.token)
            assertFalse(restarted.sessions.remembersLogin.value)
        } finally { restarted.close() }
    }

    @Test
    fun aRememberedPairIsDroppedWhenTheActiveOwnerChanges() = runTest {
        val storage = newTestStorage()
        val rig = RememberedRig(MockEngine { respond(loginBody(TOKEN)) }, storage)
        try {
            rig.rememberOnce(TOKEN)
            // Another account can never inherit this one's saved pair.
            rig.sessions.save(
                Session(
                    token = "other-owner-token",
                    userInfo = buildJsonObject { put("id", "fixture-other-owner") },
                    deptInfo = buildJsonObject { put("schoolName", "fixture-school") },
                ),
            )
            assertFalse(rig.sessions.remembersLogin.value)
            assertFalse(assertNotNull(storage.get(SessionStore.STORAGE_KEY)).contains(PASSWORD))
        } finally { rig.close() }
    }

    @Test
    fun aValidRestartLoadsTheTokenOnlyAndIssuesNoDuplicateLogin() = runTest {
        val storage = newTestStorage()
        val first = RememberedRig(MockEngine { respond(loginBody(TOKEN)) }, storage)
        try { first.rememberOnce(TOKEN) } finally { first.close() }

        var requests = 0
        val restarted = RememberedRig(MockEngine { requests++; error("A signed-in restart must stay offline") }, storage)
        try {
            assertEquals(TOKEN, restarted.sessions.session.value?.token)
            assertTrue(restarted.sessions.remembersLogin.value)
            assertEquals(0L, restarted.sessions.revision.value)
            // A present session has nothing to restore: no pair is spent, no login is sent.
            assertNull(restarted.api.loginWithRememberedCredentials())
            assertEquals(0, requests)
            assertEquals(TOKEN, restarted.sessions.session.value?.token)
            assertTrue(restarted.sessions.remembersLogin.value)
        } finally { restarted.close() }
    }

    @Test
    fun anExpiredSessionRelogsOnceAfterRestartFromTheSavedPair() = runTest {
        val storage = rememberedSignedOutStorage()

        var requests = 0
        val restarted = RememberedRig(MockEngine { request ->
            requests++
            assertEquals(ACCOUNT, request.url.parameters["username"])
            assertEquals(PASSWORD, request.url.parameters["password"])
            assertNull(request.headers[HttpHeaders.Authorization])
            respond(loginBody("relogin-token"))
        }, storage)
        try {
            assertNull(restarted.sessions.session.value)
            assertTrue(restarted.sessions.remembersLogin.value)
            assertEquals(ApiLoginOutcome.Accepted, restarted.api.loginWithRememberedCredentials())
            assertEquals(1, requests)
            assertEquals("relogin-token", restarted.sessions.session.value?.token)
            assertEquals(OWNER, restarted.sessions.session.value?.userId)
            // The automatic login remembered again, so the next restart stays covered.
            assertTrue(restarted.sessions.remembersLogin.value)
            assertEquals(ACADEMIC_VALUE, restarted.storage.get(ACADEMIC_KEY))
            // With a session present the call is a no-op, not a second login.
            assertNull(restarted.api.loginWithRememberedCredentials())
            assertEquals(1, requests)
        } finally { restarted.close() }

        val next = RememberedRig(MockEngine { error("A restored session needs no request") }, storage)
        try {
            assertEquals("relogin-token", next.sessions.session.value?.token)
            assertTrue(next.sessions.remembersLogin.value)
        } finally { next.close() }
    }

    @Test
    fun aMismatchedReturnedOwnerIsRejectedAndDiscardsThePair() = runTest {
        val storage = rememberedSignedOutStorage()
        var requests = 0
        val rig = RememberedRig(
            MockEngine { requests++; respond(loginBody("wrong-owner-token", owner = "fixture-other-owner")) },
            storage,
        )
        try {
            val outcome = rig.api.loginWithRememberedCredentials()
            assertEquals(ApiLoginIssue.AUTHENTICATION, assertIs<ApiLoginOutcome.Rejected>(outcome).issue)
            assertEquals(1, requests)
            assertNull(rig.sessions.session.value)
            assertFalse(rig.sessions.remembersLogin.value)
            assertEquals(ACADEMIC_VALUE, rig.storage.get(ACADEMIC_KEY))
        } finally { rig.close() }

        // The discarded pair is gone from disk: no restart can silently sign in as someone else.
        var requestsAfterRestart = 0
        val restarted = RememberedRig(MockEngine { requestsAfterRestart++; error("No pair may be left") }, storage)
        try {
            assertFalse(restarted.sessions.remembersLogin.value)
            assertNull(restarted.api.loginWithRememberedCredentials())
            assertEquals(0, requestsAfterRestart)
            assertNull(restarted.storage.get(SessionStore.STORAGE_KEY))
        } finally { restarted.close() }
    }

    @Test
    fun knownRefusalsDiscardThePairWhileUncertainOutcomesPreserveIt() = runTest {
        val cases = listOf(
            RefusalCase(MockEngine { respond("{\"code\":400,\"data\":\"\",\"message\":\"fixture refusal\"}") }, ApiLoginIssue.BUSINESS, rejected = true, keepsPair = false),
            RefusalCase(MockEngine { respond("", HttpStatusCode.Unauthorized) }, ApiLoginIssue.AUTHENTICATION, rejected = true, keepsPair = false),
            RefusalCase(MockEngine { respond("{\"code\":401}") }, ApiLoginIssue.AUTHENTICATION, rejected = true, keepsPair = false),
            RefusalCase(MockEngine { throw IOException("https://fixture.invalid/login?password=fixture-secret") }, ApiLoginIssue.NETWORK, rejected = false, keepsPair = true),
            RefusalCase(MockEngine { respond("<server stack trace>", HttpStatusCode.InternalServerError) }, ApiLoginIssue.HTTP, rejected = false, keepsPair = true),
            RefusalCase(MockEngine { respond("malformed") }, ApiLoginIssue.MALFORMED, rejected = false, keepsPair = true),
        )
        for (case in cases) {
            val storage = rememberedSignedOutStorage()
            val rig = RememberedRig(case.engine, storage)
            try {
                val outcome = assertNotNull(rig.api.loginWithRememberedCredentials())
                if (case.rejected) assertEquals(case.issue, assertIs<ApiLoginOutcome.Rejected>(outcome).issue)
                else assertEquals(case.issue, assertIs<ApiLoginOutcome.Unknown>(outcome).issue)
                assertNull(rig.sessions.session.value)
                assertEquals(case.keepsPair, rig.sessions.remembersLogin.value, "remembered flag for ${case.issue}")
                assertEquals(ACADEMIC_VALUE, storage.get(ACADEMIC_KEY))
            } finally { rig.close() }

            val restarted = RememberedRig(MockEngine { error("A restart must not need a request here") }, storage)
            try {
                assertEquals(case.keepsPair, restarted.sessions.remembersLogin.value, "durable pair for ${case.issue}")
            } finally { restarted.close() }
        }
    }

    @Test
    fun automaticLoginRunsOncePerSignedOutEpochAndTheCooldownStopsTheLoop() = runTest {
        val storage = rememberedSignedOutStorage()
        var requests = 0
        val rig = RememberedRig(MockEngine { request ->
            requests++
            when {
                request.url.parameters["username"] == null -> respond("", HttpStatusCode.Unauthorized)
                requests == 1 -> throw IOException("fixture-network-failure")
                else -> respond(loginBody("fresh-manual-token"))
            }
        }, storage)
        try {
            // An uncertain failure keeps the pair but consumes this signed-out epoch.
            assertEquals(ApiLoginIssue.NETWORK, assertIs<ApiLoginOutcome.Unknown>(assertNotNull(rig.api.loginWithRememberedCredentials())).issue)
            assertEquals(1, requests)
            assertTrue(rig.sessions.remembersLogin.value)
            assertNull(rig.api.loginWithRememberedCredentials())
            assertEquals(1, requests)

            // A brand-new token rejected by the very next read must not loop: the monotonic
            // cooldown blocks the retry even though a pair is still saved.
            rig.rememberOnce("fresh-manual-token")
            val expired = rig.expireViaUnauthorized()
            assertIs<ApiError.Authentication>(expired)
            assertNull(rig.sessions.session.value)
            assertTrue(rig.sessions.remembersLogin.value)
            assertNull(rig.api.loginWithRememberedCredentials())
            assertEquals(3, requests)
        } finally { rig.close() }

        // A restart has no cooldown mark, and the pair is still there for one more attempt.
        var restartRequests = 0
        val restarted = RememberedRig(MockEngine { restartRequests++; respond(loginBody("post-restart-token")) }, storage)
        try {
            assertEquals(ApiLoginOutcome.Accepted, restarted.api.loginWithRememberedCredentials())
            assertEquals(1, restartRequests)
            assertEquals("post-restart-token", restarted.sessions.session.value?.token)
        } finally { restarted.close() }
    }

    @Test
    fun anOpenManualClaimBlocksTheAutomaticLoginWithoutIssuingARequest() = runTest {
        val storage = rememberedSignedOutStorage()
        var requests = 0
        val rig = RememberedRig(MockEngine { request ->
            requests++
            assertEquals(MANUAL_ACCOUNT, request.url.parameters["username"])
            respond(loginBody("manual-token", owner = OWNER))
        }, storage)
        try {
            val manual = rig.api.captureLoginAttempt()
            assertTrue(rig.api.claimLoginAttempt(manual))
            // The newer manual SUBMIT owns the claim: the automatic path must not preempt it.
            assertNull(rig.api.loginWithRememberedCredentials())
            assertEquals(0, requests)
            assertTrue(rig.api.isLoginAttemptCurrent(manual))
            assertIs<ApiLoginOutcome.Accepted>(
                rig.api.executeLogin(manual, MANUAL_ACCOUNT, "manual-password", rememberLogin = true),
            )
            assertEquals("manual-token", rig.sessions.session.value?.token)
            assertTrue(rig.sessions.remembersLogin.value)
            assertEquals(1, requests)
        } finally { rig.close() }
    }

    @Test
    fun forgettingKeepsTheActiveSessionAndOnlyStopsAutomaticLogin() = runTest {
        val storage = newTestStorage()
        val rig = RememberedRig(MockEngine { respond(loginBody(TOKEN)) }, storage)
        try {
            rig.rememberOnce(TOKEN)
            val binding = assertNotNull(rig.api.captureSessionBinding())
            val revision = rig.sessions.revision.value
            rig.sessions.forgetRememberedLogin()
            assertFalse(rig.sessions.remembersLogin.value)
            // The signed-in state is untouched, including the request authority already handed out.
            assertEquals(TOKEN, rig.sessions.session.value?.token)
            assertEquals(revision, rig.sessions.revision.value)
            assertTrue(rig.api.isBindingCurrent(binding))
            assertEquals(ACADEMIC_VALUE, storage.get(ACADEMIC_KEY))
        } finally { rig.close() }

        val restarted = RememberedRig(MockEngine { error("A restored session needs no request") }, storage)
        try {
            assertEquals(TOKEN, restarted.sessions.session.value?.token)
            assertFalse(restarted.sessions.remembersLogin.value)
            assertNull(restarted.api.loginWithRememberedCredentials())
        } finally { restarted.close() }

        // Signed out, the same call removes the pair instead of leaving a dead record behind.
        val signedOut = rememberedSignedOutStorage()
        val forgetting = RememberedRig(MockEngine { error("No request expected") }, signedOut)
        try {
            forgetting.sessions.forgetRememberedLogin()
            assertFalse(forgetting.sessions.remembersLogin.value)
            assertNull(signedOut.get(SessionStore.STORAGE_KEY))
            assertEquals(ACADEMIC_VALUE, signedOut.get(ACADEMIC_KEY))
        } finally { forgetting.close() }
    }

    @Test
    fun logoutAndBindingClearRemoveThePair() = runTest {
        val clearedStorage = newTestStorage()
        val cleared = RememberedRig(MockEngine { respond(loginBody(TOKEN)) }, clearedStorage)
        try {
            cleared.rememberOnce(TOKEN)
            val binding = assertNotNull(cleared.api.captureSessionBinding())
            assertTrue(cleared.api.clearCurrentBinding(binding))
            assertNull(cleared.sessions.session.value)
            assertFalse(cleared.sessions.remembersLogin.value)
            assertEquals(ACADEMIC_VALUE, clearedStorage.get(ACADEMIC_KEY))
        } finally { cleared.close() }
        val afterClear = RememberedRig(MockEngine { error("No pair may survive") }, clearedStorage)
        try {
            assertNull(afterClear.sessions.session.value)
            assertFalse(afterClear.sessions.remembersLogin.value)
            assertNull(afterClear.api.loginWithRememberedCredentials())
        } finally { afterClear.close() }

        val logoutStorage = newTestStorage()
        val logout = RememberedRig(MockEngine { respond(loginBody(TOKEN)) }, logoutStorage)
        try {
            logout.rememberOnce(TOKEN)
            logout.sessions.clear()
            assertNull(logout.sessions.session.value)
            assertFalse(logout.sessions.remembersLogin.value)
            assertNull(logoutStorage.get(SessionStore.STORAGE_KEY))
            assertEquals(ACADEMIC_VALUE, logoutStorage.get(ACADEMIC_KEY))
        } finally { logout.close() }
        val afterLogout = RememberedRig(MockEngine { error("No pair may survive a logout") }, logoutStorage)
        try {
            assertFalse(afterLogout.sessions.remembersLogin.value)
            assertNull(afterLogout.api.loginWithRememberedCredentials())
        } finally { afterLogout.close() }
    }

    @Test
    fun aStaleBindingCannotDiscardANewerRememberedPair() = runTest {
        var granted = "token-first"
        val storage = newTestStorage()
        val rig = RememberedRig(MockEngine { respond(loginBody(granted)) }, storage)
        try {
            rig.rememberOnce("token-first")
            val stale = assertNotNull(rig.api.captureSessionBinding())
            granted = "token-second"
            rig.rememberOnce("token-second")
            assertFalse(rig.api.clearCurrentBinding(stale))
            assertEquals("token-second", rig.sessions.session.value?.token)
            assertTrue(rig.sessions.remembersLogin.value)
            assertTrue(assertNotNull(storage.get(SessionStore.STORAGE_KEY)).contains(PASSWORD))
        } finally { rig.close() }
    }

    @Test
    fun anUnauthorizedRequiredRequestExpiresTheTokenOnlyAndIsNeverReplayed() = runTest {
        val storage = newTestStorage()
        var requests = 0
        val rig = RememberedRig(MockEngine { request ->
            requests++
            if (request.url.parameters["username"] != null) respond(loginBody(TOKEN)) else respond("", HttpStatusCode.Unauthorized)
        }, storage)
        try {
            rig.rememberOnce(TOKEN)
            val refused = rig.expireViaUnauthorized()
            assertIs<ApiError.Authentication>(refused)
            // One request, one expiry: the refused call is never replayed and no login is attempted.
            assertEquals(2, requests)
            assertNull(rig.sessions.session.value)
            assertTrue(rig.sessions.remembersLogin.value)
            assertEquals(ACADEMIC_VALUE, rig.storage.get(ACADEMIC_KEY))
        } finally { rig.close() }

        val restarted = RememberedRig(MockEngine { error("The token expired; only the pair remains") }, storage)
        try {
            assertNull(restarted.sessions.session.value)
            assertTrue(restarted.sessions.remembersLogin.value)
        } finally { restarted.close() }
    }

    @Test
    fun lateLogoutOrManualLoginSupersedesAnInFlightAutomaticLogin() = runTest {
        for (supersede in listOf("logout", "manual")) {
            val storage = rememberedSignedOutStorage()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var requests = 0
            // The late automatic login hangs in this client's engine while the store moves beneath
            // it; a manual login therefore arrives through a second client over the same store.
            val rig = RememberedRig(MockEngine { request ->
                requests++
                assertEquals(ACCOUNT, request.url.parameters["username"])
                entered.complete(Unit)
                release.await()
                respond(loginBody("late-auto-token"))
            }, storage, peerEngine = MockEngine { request ->
                assertEquals(MANUAL_ACCOUNT, request.url.parameters["username"])
                respond(loginBody("manual-token", owner = OWNER))
            })
            try {
                val pending = async { rig.api.loginWithRememberedCredentials() }
                entered.await()
                if (supersede == "logout") {
                    rig.sessions.clear()
                } else {
                    val manual = rig.peer.captureLoginAttempt()
                    assertTrue(rig.peer.claimLoginAttempt(manual))
                    assertIs<ApiLoginOutcome.Accepted>(rig.peer.executeLogin(manual, MANUAL_ACCOUNT, "manual-password"))
                    assertEquals("manual-token", rig.sessions.session.value?.token)
                }
                release.complete(Unit)
                val late = pending.await()
                assertEquals(ApiLoginIssue.SESSION_CHANGED, assertIs<ApiLoginOutcome.Unknown>(late).issue)
                assertEquals(1, requests)
                when (supersede) {
                    "logout" -> {
                        assertNull(rig.sessions.session.value)
                        assertFalse(rig.sessions.remembersLogin.value)
                        assertNull(storage.get(SessionStore.STORAGE_KEY))
                    }
                    else -> {
                        // The late response never overwrites the manual login nor restores its pair.
                        assertEquals("manual-token", rig.sessions.session.value?.token)
                        assertFalse(rig.sessions.remembersLogin.value)
                        val record = assertNotNull(storage.get(SessionStore.STORAGE_KEY))
                        assertFalse(record.contains("late-auto-token"))
                        assertFalse(record.contains(PASSWORD))
                    }
                }
                assertEquals(ACADEMIC_VALUE, storage.get(ACADEMIC_KEY))
            } finally {
                release.complete(Unit)
                rig.close()
            }

            val restarted = RememberedRig(MockEngine { error("Nothing pending may be replayed") }, storage)
            try {
                assertNull(restarted.api.loginWithRememberedCredentials())
                when (supersede) {
                    "logout" -> assertNull(restarted.sessions.session.value)
                    else -> assertEquals("manual-token", restarted.sessions.session.value?.token)
                }
                assertFalse(restarted.sessions.remembersLogin.value)
            } finally { restarted.close() }
        }
    }

    @Test
    fun anUnknownStorageOutcomeKeepsThePairForALaterAttempt() = runTest {
        val storage = rememberedSignedOutStorage()
        var requests = 0
        val rig = RememberedRig(MockEngine { requests++; respond(loginBody("unpersisted-token")) }, FailWriteStore(storage))
        try {
            assertTrue(rig.sessions.remembersLogin.value)
            val outcome = assertNotNull(rig.api.loginWithRememberedCredentials())
            assertEquals(ApiLoginIssue.STORAGE, assertIs<ApiLoginOutcome.Unknown>(outcome).issue)
            assertEquals(1, requests)
            // An unknown local outcome publishes nothing and never discards the user's choice.
            assertNull(rig.sessions.session.value)
            assertTrue(rig.sessions.remembersLogin.value)
        } finally { rig.close() }

        var restartedRequests = 0
        val restarted = RememberedRig(MockEngine { restartedRequests++; respond(loginBody("persisted-token")) }, storage)
        try {
            assertTrue(restarted.sessions.remembersLogin.value)
            assertEquals(ApiLoginOutcome.Accepted, restarted.api.loginWithRememberedCredentials())
            assertEquals(1, restartedRequests)
            assertEquals("persisted-token", restarted.sessions.session.value?.token)
            assertTrue(restarted.sessions.remembersLogin.value)
        } finally { restarted.close() }
    }
}

private const val ACCOUNT = "fixture-remembered-account"
private const val MANUAL_ACCOUNT = "fixture-manual-account"
private const val PASSWORD = "fixture-remembered-password !@#"
private const val OWNER = "fixture-remembered-owner"
private const val TOKEN = "fixture-remembered-token"
private const val ACADEMIC_KEY = "better-zslf.schedule.encrypted.v1"
private const val ACADEMIC_VALUE = """{"fixture":"academic-slot-must-survive"}"""

private class RefusalCase(
    val engine: MockEngine,
    val issue: ApiLoginIssue,
    val rejected: Boolean,
    val keepsPair: Boolean,
)

/** Owns only core networking/session objects: one store, one derived client, no application wiring. */
private class RememberedRig(
    engine: MockEngine,
    val storage: KeyValueStore,
    peerEngine: MockEngine? = null,
    nowMillis: () -> Long = { 0L },
) {
    private val http = HttpClient(engine)
    private val peerHttp = peerEngine?.let { HttpClient(it) }
    val sessions = SessionStore(storage)
    val api = ApiClient(http, sessions, rememberedApiConfig(), nowMillis = nowMillis)

    /** A second client over the same store; MockEngine serializes, so it needs its own engine. */
    val peer: ApiClient = peerHttp?.let { ApiClient(it, sessions, rememberedApiConfig(), nowMillis = nowMillis) } ?: api

    /** A manual remembering submit, the only way a pair is ever written. */
    suspend fun rememberOnce(token: String) {
        val attempt = api.captureLoginAttempt()
        assertTrue(api.claimLoginAttempt(attempt))
        assertIs<ApiLoginOutcome.Accepted>(api.executeLogin(attempt, ACCOUNT, PASSWORD, rememberLogin = true))
        assertEquals(token, sessions.session.value?.token)
        assertTrue(sessions.remembersLogin.value)
    }

    suspend fun plainLogin(token: String) {
        val attempt = api.captureLoginAttempt()
        assertTrue(api.claimLoginAttempt(attempt))
        assertIs<ApiLoginOutcome.Accepted>(api.executeLogin(attempt, ACCOUNT, PASSWORD))
        assertEquals(token, sessions.session.value?.token)
    }

    /** A required authenticated read refused with 401: the token expires, the choice is kept. */
    suspend fun expireViaUnauthorized(): ApiError {
        val failure = assertIs<ApiResult.Failure>(api.execute(ApiEndpoint.USER_INFO))
        return failure.error
    }

    fun close() { api.close(); if (peer !== api) peer.close(); peerHttp?.close(); http.close() }
}

private fun rememberedApiConfig() = ApiConfig(
    appBaseUrl = "https://app.fixture.invalid/app",
    runBaseUrl = "https://run.fixture.invalid",
    filesBaseUrl = "https://files.fixture.invalid/userfiles/",
)

private fun newTestStorage() = MemoryKeyValueStore().apply { put(ACADEMIC_KEY, ACADEMIC_VALUE) }

/** A pair saved while signed in, then expired by a real 401: the signed-out-but-remembered restart state. */
private suspend fun rememberedSignedOutStorage(): MemoryKeyValueStore {
    val storage = newTestStorage()
    val rig = RememberedRig(MockEngine { request ->
        if (request.url.parameters["username"] != null) respond(loginBody(TOKEN)) else respond("", HttpStatusCode.Unauthorized)
    }, storage)
    try {
        rig.rememberOnce(TOKEN)
        rig.expireViaUnauthorized()
        assertNull(rig.sessions.session.value)
        assertTrue(rig.sessions.remembersLogin.value)
    } finally { rig.close() }
    return storage
}

private fun loginBody(token: String, owner: String? = OWNER): String =
    if (owner == null) {
        """{"code":200,"data":{"accessToken":"$token","userInfo":{},"deptInfo":{"schoolName":"fixture-school"}},"message":"ok"}"""
    } else {
        """{"code":200,"data":{"accessToken":"$token","userInfo":{"id":"$owner"},"deptInfo":{"schoolName":"fixture-school"},"mapToken":"fixture-map","mapWebType":"1"},"message":"ok"}"""
    }

/** Reads always work; the login commit write fails — the shape of an unknown local outcome. */
private class FailWriteStore(private val backing: KeyValueStore) : KeyValueStore {
    override fun get(key: String): String? = backing.get(key)
    override fun put(key: String, value: String) { error("fixture storage write failure") }
    override fun remove(key: String) { backing.remove(key) }
    override fun clear() { backing.clear() }
}

/** Records every written key so a test can prove no second storage slot appeared. */
private class RecordingStore(private val backing: KeyValueStore, private val written: MutableSet<String>) : KeyValueStore by backing {
    override fun put(key: String, value: String) { written.add(key); backing.put(key, value) }
}
