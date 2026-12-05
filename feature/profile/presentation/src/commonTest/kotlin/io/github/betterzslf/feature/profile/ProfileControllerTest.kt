package io.github.betterzslf.feature.profile

import io.github.betterzslf.core.model.Session
import io.github.betterzslf.core.result.ApiError
import io.github.betterzslf.core.result.ApiResult
import io.github.betterzslf.core.text.AppText
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.*

/**
 * Fixture seam (disclosed): local byte-equal copies of the shared fixtureSession and of the domain
 * test's profilePngHeader — internal helpers are module-scoped, so this module's test carries its
 * own copies instead of importing them across the module boundary.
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

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileControllerTest {
    private fun session(id: String = "fixture-A", token: String = "fixture-token-A") = fixtureSession(token).copy(userInfo = buildJsonObject { put("id", id) })
    private class FakeProfiles(private val sessions: MutableStateFlow<Session?>) : ProfileSource {
        var fieldsCalls = 0; var statsCalls = 0; var photoCalls = 0
        var fieldsGate: CompletableDeferred<Unit>? = null
        var metadata: ProfilePhotoMetadata = ProfilePhotoMetadata.Empty
        var onPhoto: (() -> Unit)? = null
        var fail = false
        /** Mirrors the transport: the cache-only window refuses all three reads without HTTP. */
        var cacheOnly = false
        override fun boundToCurrentSession(): BoundProfileSource? {
            val captured = sessions.value ?: return null
            return object : BoundProfileSource {
                override val isBoundToCurrentSession: Boolean get() = sessions.value?.userId == captured.userId && sessions.value?.token == captured.token
                override suspend fun readFields(): ApiResult<ProfileFields> {
                    fieldsCalls++; fieldsGate?.await()
                    return when {
                        cacheOnly -> ApiResult.Failure(ApiError.Maintenance)
                        fail -> ApiResult.Failure(ApiError.Decode())
                        else -> ApiResult.Success(ProfileFields(captured.userId, "Fixture school", "Fixture student", "Fixture account", "Fixture role", null))
                    }
                }
                override suspend fun readStatistics(): ApiResult<ProfileStatistics> {
                    statsCalls++
                    return when {
                        cacheOnly -> ApiResult.Failure(ApiError.Maintenance)
                        fail -> ApiResult.Failure(ApiError.Network())
                        else -> ApiResult.Success(ProfileStatistics(1, 2, 3))
                    }
                }
                override suspend fun readPhotoMetadata(): ApiResult<ProfilePhotoMetadata> {
                    photoCalls++; onPhoto?.invoke()
                    return when {
                        cacheOnly -> ApiResult.Failure(ApiError.Maintenance)
                        fail -> ApiResult.Failure(ApiError.Decode())
                        else -> ApiResult.Success(metadata)
                    }
                }
            }
        }
    }
    private class FakeAvatars : AvatarSource {
        var calls = 0
        override suspend fun load(resource: ProfilePhotoMetadata.Resource): AvatarLoadResult {
            calls++
            return AvatarLoadResult.Image(AvatarBytes(profilePngHeader(), 64, 64, AvatarFormat.PNG))
        }
    }
    private val resource = ProfilePhotoMetadata.Resource(AvatarImagePolicy.filesBaseUrl + "image/fixture.png")

    @Test
    fun constructionDoesNoHttpAndRefreshIsSingleGenerationNotThreeConcurrentRefreshes() = runTest {
        val sessions = MutableStateFlow<Session?>(session())
        val source = FakeProfiles(sessions); val avatars = FakeAvatars()
        val gate = CompletableDeferred<Unit>(); source.fieldsGate = gate
        val controller = ProfileController(source, sessions, avatars, this)
        assertEquals(0, source.fieldsCalls); assertEquals(0, avatars.calls)
        controller.refresh(); controller.refresh(); runCurrent()
        assertTrue(controller.state.value.loading); assertEquals(1, source.fieldsCalls); assertEquals(0, source.statsCalls)
        gate.complete(Unit); runCurrent()
        assertEquals("fixture-A", controller.state.value.fields?.name)
        assertEquals(1, source.statsCalls); assertEquals(1, source.photoCalls); assertEquals(0, avatars.calls)
        assertEquals(ProfileAvatarState.Empty, controller.state.value.avatar); assertFalse(controller.state.value.loading)
        assertFalse(controller.state.value.toString().contains("fixture-A"))
        controller.close()
    }

    @Test
    fun ownerTokenChangesAndLogoutSynchronouslyGateOldResultsAndClearState() = runTest {
        for (change in 0..2) {
            val sessions = MutableStateFlow<Session?>(session())
            val source = FakeProfiles(sessions); val avatars = FakeAvatars(); source.metadata = resource
            val controller = ProfileController(source, sessions, avatars, this)
            controller.refresh(); runCurrent()
            val old = assertIs<ProfileAvatarState.BytesReady>(controller.state.value.avatar).image
            sessions.value = when (change) { 0 -> session("fixture-B", "fixture-token-B"); 1 -> session(token = "new-fixture-token-A"); else -> null }
            assertNull(controller.visibleState().fields)
            runCurrent()
            assertNull(controller.state.value.fields); assertNull(controller.state.value.statistics)
            assertTrue(old.encoded.all { it == 0.toByte() })
            if (change != 2) {
                source.metadata = ProfilePhotoMetadata.Empty
                controller.refresh(); runCurrent()
                assertEquals(sessions.value?.userId, controller.state.value.fields?.name)
            } else {
                controller.refresh(); runCurrent(); assertFalse(controller.state.value.hasSession)
            }
            controller.close()
        }
    }

    @Test
    fun cancelWhileReadingPreventsLateFieldsAndNeverAutoRetries() = runTest {
        val sessions = MutableStateFlow<Session?>(session())
        val source = FakeProfiles(sessions); val avatars = FakeAvatars()
        val gate = CompletableDeferred<Unit>(); source.fieldsGate = gate
        val controller = ProfileController(source, sessions, avatars, this)
        controller.refresh(); runCurrent(); controller.cancel(); runCurrent()
        gate.complete(Unit); runCurrent()
        assertTrue(controller.state.value.cancelled); assertNull(controller.state.value.fields)
        assertEquals(1, source.fieldsCalls); assertEquals(0, source.statsCalls); assertEquals(0, source.photoCalls); assertEquals(0, avatars.calls)
        source.fieldsGate = null; controller.refresh(); runCurrent()
        assertEquals(2, source.fieldsCalls); assertNotNull(controller.state.value.fields)
        controller.close()
    }

    @Test
    fun lateAvatarThatIgnoresCancellationIsDiscardedAndItsBytesAreCleared() = runTest {
        val sessions = MutableStateFlow<Session?>(session())
        val source = FakeProfiles(sessions); source.metadata = resource
        var continuation: Continuation<AvatarLoadResult>? = null
        val avatars = object : AvatarSource {
            override suspend fun load(resource: ProfilePhotoMetadata.Resource): AvatarLoadResult = suspendCoroutine { continuation = it }
        }
        val controller = ProfileController(source, sessions, avatars, this)
        controller.refresh(); runCurrent(); assertNotNull(continuation)
        sessions.value = session("fixture-B", "fixture-token-B"); runCurrent()
        source.metadata = ProfilePhotoMetadata.Empty
        controller.refresh(); runCurrent(); assertEquals("fixture-B", controller.state.value.fields?.name)
        val late = AvatarBytes(profilePngHeader(), 64, 64, AvatarFormat.PNG)
        continuation!!.resume(AvatarLoadResult.Image(late)); runCurrent()
        assertTrue(late.encoded.all { it == 0.toByte() })
        assertEquals("fixture-B", controller.state.value.fields?.name); assertEquals(ProfileAvatarState.Empty, controller.state.value.avatar)
        controller.close()
    }

    @Test
    fun metadataOwnerChangeStopsBeforeAnyPublicAvatarGet() = runTest {
        val sessions = MutableStateFlow<Session?>(session())
        val source = FakeProfiles(sessions); source.metadata = resource
        source.onPhoto = { sessions.value = session("fixture-B", "fixture-token-B") }
        val avatars = FakeAvatars(); val controller = ProfileController(source, sessions, avatars, this)
        controller.refresh(); runCurrent()
        assertEquals(0, avatars.calls); assertNull(controller.visibleState().fields)
        assertEquals(ProfileAvatarState.Unrequested, controller.state.value.avatar)
        controller.close()
    }

    @Test
    fun refreshDecodeFailureAndDisposeOnlyClearTheMatchingGeneration() = runTest {
        val sessions = MutableStateFlow<Session?>(session())
        val source = FakeProfiles(sessions); source.metadata = resource
        val avatars = FakeAvatars(); val controller = ProfileController(source, sessions, avatars, this)
        controller.refresh(); runCurrent()
        val first = assertIs<ProfileAvatarState.BytesReady>(controller.state.value.avatar).image
        controller.refresh(); runCurrent()
        val second = assertIs<ProfileAvatarState.BytesReady>(controller.state.value.avatar).image
        assertTrue(first.encoded.all { it == 0.toByte() }); assertEquals(2, avatars.calls)
        controller.avatarDecodeFailed(first); assertSame(second, assertIs<ProfileAvatarState.BytesReady>(controller.state.value.avatar).image)
        controller.avatarDecodeFailed(second)
        assertEquals(ProfileAvatarState.Failed(AvatarIssue.DECODE), controller.state.value.avatar)
        assertTrue(second.encoded.all { it == 0.toByte() }); runCurrent(); assertEquals(2, avatars.calls)
        controller.refresh(); runCurrent(); val third = assertIs<ProfileAvatarState.BytesReady>(controller.state.value.avatar).image
        controller.close(); controller.close()
        assertTrue(third.encoded.all { it == 0.toByte() }); assertNull(controller.state.value.fields)
        controller.refresh(); runCurrent(); assertEquals(3, avatars.calls)
    }

    @Test
    fun sameValueSaveHidesFieldsAndClearsAvatarBeforeTheRevisionCollectorRuns() = runTest {
        val original = session()
        val sessions = MutableStateFlow<Session?>(original)
        val revisions = MutableStateFlow(0L)
        val source = FakeProfiles(sessions).apply { metadata = resource }
        val avatars = FakeAvatars()
        val controller = ProfileController(source, sessions, avatars, this, sessionRevision = revisions)
        runCurrent()
        assertEquals(0, source.fieldsCalls); assertEquals(0, avatars.calls)
        controller.refresh(); runCurrent()
        val old = assertIs<ProfileAvatarState.BytesReady>(controller.state.value.avatar).image
        revisions.value++
        sessions.value = original.copy()
        // No scheduler advance: equal Session values do not emit, and the epoch collector is queued.
        val hidden = controller.visibleState()
        assertNull(hidden.fields); assertNull(hidden.statistics)
        assertEquals(ProfileAvatarState.Unrequested, hidden.avatar)
        assertTrue(old.encoded.all { it == 0.toByte() })
        controller.avatarDecodeFailed(old)
        assertEquals(ProfileAvatarState.Unrequested, controller.state.value.avatar)
        runCurrent()
        assertEquals(1, source.fieldsCalls); assertEquals(1, avatars.calls)
        assertNull(controller.visibleState().fields)
        source.metadata = ProfilePhotoMetadata.Empty
        controller.refresh(); runCurrent()
        assertEquals(2, source.fieldsCalls); assertEquals("fixture-A", controller.visibleState().fields?.name)
        assertEquals(ProfileAvatarState.Empty, controller.visibleState().avatar)
        controller.close()
    }

    @Test
    fun clearThenSameSessionSaveCannotReviveFieldsOrDecodeAnOldAvatarBeforeCollectors() = runTest {
        val original = session()
        val sessions = MutableStateFlow<Session?>(original)
        val revisions = MutableStateFlow(0L)
        val source = FakeProfiles(sessions).apply { metadata = resource }
        val avatars = FakeAvatars()
        val controller = ProfileController(source, sessions, avatars, this, sessionRevision = revisions)
        controller.refresh(); runCurrent()
        val old = assertIs<ProfileAvatarState.BytesReady>(controller.state.value.avatar).image
        revisions.value++; sessions.value = null
        revisions.value++; sessions.value = original
        // A late platform decoder callback is not authority to publish against the new epoch.
        controller.avatarDecodeFailed(old)
        assertIs<ProfileAvatarState.BytesReady>(controller.state.value.avatar)
        val hidden = controller.visibleState()
        assertNull(hidden.fields); assertNull(hidden.statistics)
        assertEquals(ProfileAvatarState.Unrequested, hidden.avatar)
        assertTrue(old.encoded.all { it == 0.toByte() })
        runCurrent()
        assertEquals(1, source.fieldsCalls); assertEquals(1, avatars.calls)
        assertNull(controller.state.value.fields)
        source.metadata = ProfilePhotoMetadata.Empty
        controller.refresh(); runCurrent()
        assertEquals(2, source.fieldsCalls); assertEquals("fixture-A", controller.visibleState().fields?.name)
        assertEquals(ProfileAvatarState.Empty, controller.visibleState().avatar)
        controller.close()
    }

    @Test
    fun epochChangedInsideAFieldReturnIsCheckedBeforePublishingOrStartingTheNextRead() = runTest {
        val original = session()
        val sessions = MutableStateFlow<Session?>(original)
        val revisions = MutableStateFlow(0L)
        var fieldsCalls = 0; var statsCalls = 0; var photoCalls = 0
        val source = object : ProfileSource {
            override fun boundToCurrentSession(): BoundProfileSource = object : BoundProfileSource {
                // Deliberately owner/token-only: the controller must supply its own epoch fence.
                override val isBoundToCurrentSession: Boolean get() = sessions.value == original
                override suspend fun readFields(): ApiResult<ProfileFields> {
                    fieldsCalls++
                    if (fieldsCalls == 1) { revisions.value++; sessions.value = original.copy() }
                    return ApiResult.Success(ProfileFields("read-$fieldsCalls", null, null, null, null, null))
                }
                override suspend fun readStatistics(): ApiResult<ProfileStatistics> {
                    statsCalls++; return ApiResult.Success(ProfileStatistics(1, 2, 3))
                }
                override suspend fun readPhotoMetadata(): ApiResult<ProfilePhotoMetadata> {
                    photoCalls++; return ApiResult.Success(ProfilePhotoMetadata.Empty)
                }
            }
        }
        val avatars = FakeAvatars()
        val controller = ProfileController(source, sessions, avatars, this, sessionRevision = revisions)
        controller.refresh(); runCurrent()
        assertNull(controller.visibleState().fields)
        assertEquals(1, fieldsCalls); assertEquals(0, statsCalls); assertEquals(0, photoCalls)
        assertEquals(0, avatars.calls); assertFalse(controller.state.value.loading)
        runCurrent(); assertEquals(1, fieldsCalls)
        controller.refresh(); runCurrent()
        assertEquals("read-2", controller.visibleState().fields?.name)
        assertEquals(2, fieldsCalls); assertEquals(1, statsCalls); assertEquals(1, photoCalls)
        controller.close()
    }

    @Test
    fun avatarBytesReturnedAcrossAnEpochChangeAreZeroedBeforeAnyPublication() = runTest {
        val sessions = MutableStateFlow<Session?>(session())
        val revisions = MutableStateFlow(0L)
        val source = FakeProfiles(sessions).apply { metadata = resource }
        val returned = AvatarBytes(profilePngHeader(), 64, 64, AvatarFormat.PNG)
        var avatarCalls = 0
        val avatars = object : AvatarSource {
            override suspend fun load(resource: ProfilePhotoMetadata.Resource): AvatarLoadResult {
                avatarCalls++; revisions.value++
                return AvatarLoadResult.Image(returned)
            }
        }
        val controller = ProfileController(source, sessions, avatars, this, sessionRevision = revisions)
        controller.refresh(); runCurrent()
        assertTrue(returned.encoded.all { it == 0.toByte() })
        assertNull(controller.visibleState().fields)
        assertEquals(ProfileAvatarState.Unrequested, controller.state.value.avatar)
        controller.avatarDecodeFailed(returned)
        assertEquals(ProfileAvatarState.Unrequested, controller.state.value.avatar)
        assertEquals(1, source.fieldsCalls); assertEquals(1, avatarCalls)
        source.metadata = ProfilePhotoMetadata.Empty
        controller.refresh(); runCurrent()
        assertEquals("fixture-A", controller.visibleState().fields?.name)
        assertEquals(2, source.fieldsCalls); assertEquals(1, avatarCalls)
        controller.close()
    }

    @Test
    fun cancelledOldEpochAvatarThatReturnsLateCannotReplaceAnExplicitNewRefresh() = runTest {
        val original = session()
        val sessions = MutableStateFlow<Session?>(original)
        val revisions = MutableStateFlow(0L)
        val source = FakeProfiles(sessions).apply { metadata = resource }
        var continuation: Continuation<AvatarLoadResult>? = null
        var avatarCalls = 0
        val avatars = object : AvatarSource {
            override suspend fun load(resource: ProfilePhotoMetadata.Resource): AvatarLoadResult = suspendCoroutine {
                avatarCalls++; continuation = it
            }
        }
        val controller = ProfileController(source, sessions, avatars, this, sessionRevision = revisions)
        controller.refresh(); runCurrent(); assertNotNull(continuation)
        revisions.value++; sessions.value = null
        revisions.value++; sessions.value = original
        assertNull(controller.visibleState().fields)
        runCurrent(); assertEquals(1, source.fieldsCalls); assertEquals(1, avatarCalls)
        source.metadata = ProfilePhotoMetadata.Empty
        controller.refresh(); runCurrent()
        assertEquals("fixture-A", controller.visibleState().fields?.name)
        val late = AvatarBytes(profilePngHeader(), 64, 64, AvatarFormat.PNG)
        continuation!!.resume(AvatarLoadResult.Image(late)); runCurrent()
        assertTrue(late.encoded.all { it == 0.toByte() })
        controller.avatarDecodeFailed(late)
        assertEquals("fixture-A", controller.visibleState().fields?.name)
        assertEquals(ProfileAvatarState.Empty, controller.state.value.avatar)
        assertEquals(2, source.fieldsCalls); assertEquals(1, avatarCalls)
        controller.close()
    }

    @Test
    fun fixedReadErrorsDoNotInventEmptyFieldsOrLeakBackendDetails() = runTest {
        val sessions = MutableStateFlow<Session?>(session())
        val source = FakeProfiles(sessions); source.fail = true
        val avatars = FakeAvatars(); val controller = ProfileController(source, sessions, avatars, this)
        controller.refresh(); runCurrent()
        assertNull(controller.state.value.fields); assertNull(controller.state.value.statistics)
        assertEquals(ProfileReadIssue.MALFORMED, controller.state.value.fieldsIssue)
        assertEquals(ProfileReadIssue.FAILED, controller.state.value.statisticsIssue)
        assertEquals(ProfileReadIssue.MALFORMED, controller.state.value.photoIssue)
        assertEquals(0, avatars.calls)
        controller.close()
    }

    @Test
    fun cacheOnlyFirstReadReportsMaintenanceOnceAndStopsBeforeLaterEndpoints() = runTest {
        val sessions = MutableStateFlow<Session?>(session())
        val source = FakeProfiles(sessions); source.cacheOnly = true
        val avatars = FakeAvatars(); val controller = ProfileController(source, sessions, avatars, this)
        controller.refresh(); runCurrent()
        assertEquals(1, source.fieldsCalls)
        // Fields are not readable at all, so statistics/photo must not be asked: no invented reads.
        assertEquals(0, source.statsCalls); assertEquals(0, source.photoCalls); assertEquals(0, avatars.calls)
        val state = controller.state.value
        assertNull(state.fields); assertNull(state.statistics)
        assertEquals(ProfileReadIssue.MAINTENANCE, state.fieldsIssue)
        assertEquals(ProfileReadIssue.MAINTENANCE, state.statisticsIssue)
        assertEquals(ProfileReadIssue.MAINTENANCE, state.photoIssue)
        assertEquals(ProfileAvatarState.Unrequested, state.avatar)
        assertFalse(state.loading)
        assertEquals(profileReadMessage(ProfileReadIssue.MAINTENANCE), AppText.Common.SCHOOL_CACHE_ONLY)
        assertFalse(state.toString().contains("fixture-A"))
        controller.close()
    }

    @Test
    fun cacheOnlyRefreshKeepsOwnedFieldsStatsAndAvatarBytesInsteadOfBlankingTheProfile() = runTest {
        val sessions = MutableStateFlow<Session?>(session())
        val source = FakeProfiles(sessions).apply { metadata = resource }
        val avatars = FakeAvatars(); val controller = ProfileController(source, sessions, avatars, this)
        controller.refresh(); runCurrent()
        val shown = assertIs<ProfileAvatarState.BytesReady>(controller.state.value.avatar).image
        val original = shown.encoded.copyOf()
        assertTrue(original.any { it != 0.toByte() })
        source.cacheOnly = true
        controller.refresh(); runCurrent()
        // The blocked refresh must not blank what the owner could already read.
        assertEquals("fixture-A", controller.state.value.fields?.name)
        assertEquals(ProfileStatistics(1, 2, 3), controller.state.value.statistics)
        assertEquals(ProfileReadIssue.MAINTENANCE, controller.state.value.fieldsIssue)
        assertEquals(ProfileReadIssue.MAINTENANCE, controller.state.value.photoIssue)
        assertSame(shown, assertIs<ProfileAvatarState.BytesReady>(controller.state.value.avatar).image)
        assertContentEquals(original, shown.encoded)
        assertEquals(1, avatars.calls)
        assertFalse(controller.state.value.loading)
        // Only an explicit later refresh can retry; the blocked one scheduled nothing.
        runCurrent(); assertEquals(2, source.fieldsCalls); assertEquals(1, avatars.calls)
        source.cacheOnly = false
        controller.refresh(); runCurrent()
        assertNull(controller.state.value.fieldsIssue); assertNull(controller.state.value.photoIssue)
        assertEquals(2, avatars.calls)
        assertTrue(shown.encoded.all { it == 0.toByte() })
        controller.close()
    }

    @Test
    fun cacheOnlyAvatarReadKeepsTheAlreadyShownBytesAndOnlyExplainsTheNotice() = runTest {
        val sessions = MutableStateFlow<Session?>(session())
        val source = FakeProfiles(sessions).apply { metadata = resource }
        var blockAvatar = false
        val shown = AvatarBytes(profilePngHeader(), 64, 64, AvatarFormat.PNG)
        val avatars = object : AvatarSource {
            override suspend fun load(resource: ProfilePhotoMetadata.Resource): AvatarLoadResult =
                if (blockAvatar) AvatarLoadResult.Failed(AvatarIssue.MAINTENANCE) else AvatarLoadResult.Image(shown)
        }
        val controller = ProfileController(source, sessions, avatars, this)
        controller.refresh(); runCurrent()
        assertSame(shown, assertIs<ProfileAvatarState.BytesReady>(controller.state.value.avatar).image)
        blockAvatar = true
        controller.refresh(); runCurrent()
        // Fields were fresh this time; only the photo leg was blocked, so only its bytes are retained.
        assertNull(controller.state.value.fieldsIssue)
        assertEquals(ProfileReadIssue.MAINTENANCE, controller.state.value.photoIssue)
        assertSame(shown, assertIs<ProfileAvatarState.BytesReady>(controller.state.value.avatar).image)
        assertTrue(shown.encoded.any { it != 0.toByte() })
        assertEquals(AppText.Common.SCHOOL_CACHE_ONLY, profileReadMessage(ProfileReadIssue.MAINTENANCE))
        assertFalse(controller.state.value.toString().contains("MAINTENANCE"))
        controller.close()
    }

    @Test
    fun cacheOnlyWithoutShownBytesStaysUnrequestedAndNeverFabricatesAnAvatar() = runTest {
        val sessions = MutableStateFlow<Session?>(session())
        val source = FakeProfiles(sessions).apply { metadata = resource }
        val avatars = object : AvatarSource {
            override suspend fun load(resource: ProfilePhotoMetadata.Resource) = AvatarLoadResult.Failed(AvatarIssue.MAINTENANCE)
        }
        val controller = ProfileController(source, sessions, avatars, this)
        controller.refresh(); runCurrent()
        assertEquals("fixture-A", controller.state.value.fields?.name)
        assertEquals(ProfileAvatarState.Unrequested, controller.state.value.avatar)
        assertEquals(ProfileReadIssue.MAINTENANCE, controller.state.value.photoIssue)
        controller.close()
    }

    @Test
    fun blockedRefreshStillHonorsCancellationSessionChangesAndDisposalOverRetainedValues() = runTest {
        // 1. Cancel during a blocked refresh: retained state and its bytes must not survive.
        val sessions = MutableStateFlow<Session?>(session())
        val source = FakeProfiles(sessions).apply { metadata = resource }
        val avatars = FakeAvatars(); val controller = ProfileController(source, sessions, avatars, this)
        controller.refresh(); runCurrent()
        val shown = assertIs<ProfileAvatarState.BytesReady>(controller.state.value.avatar).image
        val gate = CompletableDeferred<Unit>(); source.fieldsGate = gate; source.cacheOnly = true
        controller.refresh(); runCurrent()
        controller.cancel(); runCurrent(); gate.complete(Unit); runCurrent()
        assertTrue(controller.state.value.cancelled); assertNull(controller.state.value.fields)
        assertNull(controller.state.value.fieldsIssue)
        assertTrue(shown.encoded.all { it == 0.toByte() })
        assertEquals(1, avatars.calls)

        // 2. An owner change while blocked still retires everything, so no later epoch inherits it.
        val other = MutableStateFlow<Session?>(session())
        val otherSource = FakeProfiles(other).apply { metadata = resource }
        val otherAvatars = FakeAvatars()
        val second = ProfileController(otherSource, other, otherAvatars, this)
        second.refresh(); runCurrent()
        val stale = assertIs<ProfileAvatarState.BytesReady>(second.state.value.avatar).image
        otherSource.cacheOnly = true
        second.refresh(); runCurrent()
        other.value = session("fixture-B", "fixture-token-B")
        assertNull(second.visibleState().fields)
        assertEquals(ProfileAvatarState.Unrequested, second.visibleState().avatar)
        assertTrue(stale.encoded.all { it == 0.toByte() })
        runCurrent(); assertNull(second.state.value.fields); assertNull(second.state.value.fieldsIssue)
        second.close()

        // 3. Close while bytes are retained from a blocked refresh releases them too.
        val thirdSessions = MutableStateFlow<Session?>(session())
        val thirdSource = FakeProfiles(thirdSessions).apply { metadata = resource }
        val thirdAvatars = FakeAvatars()
        val third = ProfileController(thirdSource, thirdSessions, thirdAvatars, this)
        third.refresh(); runCurrent()
        val kept = assertIs<ProfileAvatarState.BytesReady>(third.state.value.avatar).image
        thirdSource.cacheOnly = true
        third.refresh(); runCurrent()
        assertSame(kept, assertIs<ProfileAvatarState.BytesReady>(third.state.value.avatar).image)
        assertTrue(kept.encoded.any { it != 0.toByte() })
        third.close()
        assertTrue(kept.encoded.all { it == 0.toByte() })
        assertNull(third.state.value.fields)
        controller.close()
    }

    @Test
    fun maintenanceIssueIsTypedAndNeverDegradesIntoTheGenericFailedCopy() = runTest {
        for (issue in ProfileReadIssue.entries) {
            val message = profileReadMessage(issue)
            assertTrue(message.isNotBlank(), issue.name)
            for (marker in listOf("fixture", "://", "null", "Exception")) assertFalse(message.contains(marker), issue.name)
        }
        assertNotEquals(profileReadMessage(ProfileReadIssue.FAILED), profileReadMessage(ProfileReadIssue.MAINTENANCE))
        assertNotEquals(profileReadMessage(ProfileReadIssue.MALFORMED), profileReadMessage(ProfileReadIssue.MAINTENANCE))
        assertNotEquals(profileReadMessage(ProfileReadIssue.AUTHENTICATION), profileReadMessage(ProfileReadIssue.MAINTENANCE))
    }
}
