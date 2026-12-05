package io.github.betterzslf.feature.schedule.runtime

import io.github.betterzslf.core.storage.KeyValueStore
import io.github.betterzslf.core.storage.MemoryKeyValueStore
import io.github.betterzslf.core.text.AppText
import io.github.betterzslf.feature.schedule.*
import io.github.betterzslf.platform.*
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleRuntimeTest {
    private val term = ScheduleTerm("2026-2027-1", "合成学期", true)
    private fun snapshot(term: ScheduleTerm = this.term) = ScheduleSnapshot(term,
        listOf(ScheduleCourse("fixture-course", "合成课程", dayOfWeek = 4, periods = listOf(1, 2), weeks = listOf(1))),
        weekMondays = mapOf(1 to "2026-10-26"))
    private fun millis(value: String) = Instant.parse(value).toEpochMilliseconds()
    private val start = millis("2026-10-29T00:00:00Z")

    private class Backend(var terms: List<ScheduleTerm>, var snapshot: (ScheduleTerm) -> ScheduleSnapshot) {
        var authCalls = 0
        var fetchCalls = 0
        var termCalls = 0
        var authFailure = false
        /** Simulates the academic service being closed for the night at authenticate time. */
        var authMaintenance = false
        /** Simulates the window closing between the authentication and the timetable read. */
        var fetchMaintenance = false
        var fetchFailure: Exception? = null
        var expireNext = false
        var authGate: CompletableDeferred<Unit>? = null
        var fetchGate: CompletableDeferred<Unit>? = null
        var ignoreCancellation = false
        fun source() = object : AcademicSource {
            override suspend fun authenticate(account: String, password: String): AcademicIdentity {
                authCalls++
                authGate?.await()
                if (authMaintenance) throw AcademicMaintenanceException()
                if (authFailure) throw AcademicAuthenticationException()
                return AcademicIdentity(account)
            }
            override suspend fun terms(): List<ScheduleTerm> { termCalls++; return terms }
            override suspend fun fetch(term: ScheduleTerm): ScheduleSnapshot {
                fetchCalls++
                val gate = fetchGate
                if (ignoreCancellation) withContext(NonCancellable) { gate?.await() } else gate?.await()
                if (fetchMaintenance) throw AcademicMaintenanceException()
                if (expireNext) { expireNext = false; throw AcademicSessionExpiredException() }
                fetchFailure?.let { throw it }
                return snapshot(term)
            }
            override fun close() = Unit
        }
    }
    private class Native : ScheduleNativeBridge {
        override val supported = true
        override val capabilities = MutableStateFlow(ScheduleNativeCapabilities(supported = true))
        override val openRequests = MutableStateFlow<ScheduleNativeOpenRequest?>(null)
        var lease: String? = null
        var clearFailure = false
        var rejectPublication = false
        val publications = mutableListOf<ScheduleNativePublication>()
        override fun refreshCapabilities() = Unit
        override fun requestNotificationPermission() = true
        override fun openNotificationSettings() = true
        override fun openExactAlarmSettings() = true
        override fun openBatteryOptimizationSettings() = true
        override fun openPromotedNotificationSettings() = true
        override fun requestPinWidget(kind: ScheduleWidgetKind) = true
        override fun publish(publication: ScheduleNativePublication): Boolean {
            if (publication.ownerRevision != lease || rejectPublication) return false
            publications += publication
            return true
        }
        override fun clear(status: ScheduleNativeStatus, ownerRevision: String?) {
            lease = ownerRevision
            if (clearFailure) throw IllegalStateException("fixture failure")
        }
        override fun consumeOpenRequest() { openRequests.value = null }
        override fun close() = Unit
    }
    private class Store(val memory: MemoryKeyValueStore = MemoryKeyValueStore()) : KeyValueStore by memory {
        var failPut = false
        var failRemove = false
        var failGet = false
        override fun get(key: String): String? {
            if (failGet) throw IllegalStateException("fixture read failure")
            return memory.get(key)
        }
        override fun put(key: String, value: String) {
            if (failPut) throw IllegalStateException("fixture write failure")
            memory.put(key, value)
        }
        override fun remove(key: String) {
            if (failRemove) throw IllegalStateException("fixture removal failure")
            memory.remove(key)
        }
    }
    private fun TestScope.runtime(backend: Backend, store: KeyValueStore = MemoryKeyValueStore(), native: Native = Native(), now: () -> Long = { start }) =
        ScheduleRuntime(backgroundScope, store, backend::source, native, now)
    private suspend fun bind(runtime: ScheduleRuntime, account: String = "academic-fixture") {
        assertTrue(runtime.verifyBinding(account, "fixture-password"))
        assertTrue(runtime.confirmBinding())
    }

    @Test fun verifiedCredentialsAreNotPersistedBeforeConfirmation() = runTest {
        val store = Store()
        val backend = Backend(listOf(term), ::snapshot)
        val runtime = runtime(backend, store)
        runtime.setOwner("owner-a")
        assertTrue(runtime.state.value.showBindingPrompt)
        runtime.dismissBindingPrompt()
        assertTrue(runtime.verifyBinding("academic-fixture", "fixture-password"))
        assertNull(store.get(SchedulePersistence.DATA_KEY))
        assertNull(runtime.state.value.boundAccount)
        runtime.cancelVerification()
        assertFalse(runtime.confirmBinding())
        bind(runtime)
        assertNotNull(store.get(SchedulePersistence.DATA_KEY))
        assertEquals(term.id, runtime.state.value.snapshot?.term?.id)
        runtime.close()
    }

    @Test fun editingInputsInvalidatesLateVerification() = runTest {
        val backend = Backend(listOf(term), ::snapshot)
        backend.authGate = CompletableDeferred()
        val runtime = runtime(backend)
        runtime.setOwner("owner-a")
        var verified: Boolean? = null
        val task = backgroundScope.launch { verified = runtime.verifyBinding("academic-fixture", "fixture-password") }
        runCurrent()
        runtime.cancelVerification()
        backend.authGate!!.complete(Unit)
        task.join()
        assertEquals(false, verified)
        assertNull(runtime.state.value.verifiedAccount)
        assertFalse(runtime.confirmBinding())
        runtime.close()
    }

    @Test fun failedSaveDoesNotReplaceOriginalBindingOrHealthyCache() = runTest {
        val store = Store()
        val runtime = runtime(Backend(listOf(term), ::snapshot), store)
        runtime.setOwner("owner-a")
        bind(runtime)
        val healthy = runtime.state.value.snapshot
        assertTrue(runtime.verifyBinding("new-fixture", "another-fixture-password"))
        store.failPut = true
        assertFalse(runtime.confirmBinding())
        assertEquals("academic-fixture", runtime.state.value.boundAccount)
        assertSame(healthy, runtime.state.value.snapshot)
        assertTrue(runtime.state.value.storageFailure)
        runtime.close()
    }

    @Test fun defaultSemesterUsesSelectedOptionNotFirstOption() = runTest {
        val future = ScheduleTerm("2028-2029-2", "合成未来学期")
        val runtime = runtime(Backend(listOf(future, term), ::snapshot))
        runtime.setOwner("owner-a")
        bind(runtime)
        assertEquals(term.id, runtime.state.value.snapshot?.term?.id)
        assertEquals(term.id, runtime.state.value.sourceTermId)
        runtime.close()
    }

    @Test fun automaticDailyAttemptSurvivesRestartAndUsesSchoolMidnight() = runTest {
        val store = Store()
        val backend = Backend(listOf(term), ::snapshot)
        // 10:00 school time on two consecutive days. Both instants are outside the nightly closed
        // window, so this case measures only the per-school-day attempt ledger; the window itself
        // has its own cases below.
        var now = millis("2026-10-29T02:00:00Z")
        var runtime = runtime(backend, store, now = { now })
        runtime.setOwner("owner-a")
        bind(runtime)
        runtime.onForeground()
        val firstDayCalls = backend.fetchCalls
        repeat(3) { runtime.onForeground() }
        assertEquals(firstDayCalls, backend.fetchCalls)
        runtime.close()
        runtime = runtime(backend, store, now = { now })
        runtime.setOwner("owner-a")
        assertFalse(runtime.state.value.showBindingPrompt)
        runtime.onForeground()
        assertEquals(firstDayCalls, backend.fetchCalls)
        now = millis("2026-10-30T02:00:00Z") // The next school day, 10:00 local again.
        runtime.onForeground()
        assertEquals(firstDayCalls + 1, backend.fetchCalls)
        runtime.close()
    }

    @Test fun failedDailyAttemptDoesNotLoopButManualRefreshAlwaysWorks() = runTest {
        val backend = Backend(listOf(term), ::snapshot)
        val runtime = runtime(backend)
        runtime.setOwner("owner-a")
        bind(runtime)
        val healthy = runtime.state.value.snapshot
        backend.fetchFailure = AcademicNetworkException()
        runtime.onForeground()
        val failedCalls = backend.fetchCalls
        runtime.onForeground()
        assertEquals(failedCalls, backend.fetchCalls)
        assertSame(healthy, runtime.state.value.snapshot)
        backend.fetchFailure = null
        runtime.refresh()
        assertEquals(failedCalls + 1, backend.fetchCalls)
        runtime.close()
    }

    @Test fun concurrentAutomaticAndManualSyncShareOneTask() = runTest {
        val backend = Backend(listOf(term), ::snapshot)
        val runtime = runtime(backend)
        runtime.setOwner("owner-a")
        bind(runtime)
        val previous = backend.fetchCalls
        backend.fetchGate = CompletableDeferred()
        val auto = backgroundScope.launch { runtime.onForeground() }
        runCurrent()
        val manual = backgroundScope.launch { runtime.refresh() }
        runCurrent()
        assertEquals(previous + 1, backend.fetchCalls)
        backend.fetchGate!!.complete(Unit)
        auto.join(); manual.join()
        assertEquals(previous + 1, backend.fetchCalls)
        runtime.close()
    }

    @Test fun sessionExpiryHasOneMergedLoginAndOneReplay() = runTest {
        val backend = Backend(listOf(term), ::snapshot)
        val runtime = runtime(backend)
        runtime.setOwner("owner-a")
        bind(runtime)
        backend.expireNext = true
        val authBefore = backend.authCalls
        val readsBefore = backend.fetchCalls
        runtime.refresh()
        assertEquals(authBefore + 1, backend.authCalls)
        assertEquals(readsBefore + 2, backend.fetchCalls)
        assertFalse(runtime.state.value.needsCredentials)
        backend.authFailure = true
        backend.expireNext = true
        runtime.refresh()
        assertTrue(runtime.state.value.needsCredentials)
        assertNotNull(runtime.state.value.snapshot)
        runtime.close()
    }

    @Test fun partialResponseNeverReplacesHealthyCacheOrReminderSeed() = runTest {
        val backend = Backend(listOf(term), ::snapshot)
        val native = Native()
        val runtime = runtime(backend, native = native)
        runtime.setOwner("owner-a")
        bind(runtime)
        val healthy = runtime.state.value.snapshot
        backend.snapshot = { snapshot(it).copy(courses = emptyList(), complete = false) }
        runtime.refresh()
        assertSame(healthy, runtime.state.value.snapshot)
        assertEquals(healthy, native.publications.last().snapshot)
        assertNotNull(runtime.state.value.message)
        runtime.close()
    }

    /**
     * The slot id is an attribution stamp, not an isolation boundary: pointing the runtime at a new
     * slot re-stamps the existing binding instead of discarding it. What must still hold is that a
     * reply from the previous slot's in-flight request never writes into the record or the native
     * lease after the switch.
     */
    @Test fun delayedOldOwnerReplyCannotWriteToNewOwnerOrNativeLease() = runTest {
        val backend = Backend(listOf(term), ::snapshot)
        val store = Store()
        val native = Native()
        val runtime = runtime(backend, store, native)
        runtime.setOwner("owner-a")
        bind(runtime)
        val saved = store.get(SchedulePersistence.DATA_KEY)
        backend.fetchGate = CompletableDeferred()
        backend.ignoreCancellation = true
        val request = backgroundScope.launch { runtime.refresh() }
        runCurrent()
        runtime.setOwner("owner-b")
        val newLease = native.lease
        backend.fetchGate!!.complete(Unit)
        request.join()
        // The binding survives the slot switch and is re-attributed to the new slot.
        assertEquals("owner-b", runtime.state.value.owner)
        val after = store.get(SchedulePersistence.DATA_KEY)
        assertNotNull(after)
        // Only the attribution stamp may differ; credentials and snapshots are untouched.
        assertEquals(saved!!.replace("\"owner\":\"owner-a\"", "\"owner\":\"owner-b\""), after)
        assertEquals(newLease, native.lease)
        runtime.close()
    }

    /**
     * Data-preservation guarantee for the slot-key migration.
     *
     * Records written before the timetable was decoupled from the campus session carry
     * `owner = userId`. On upgrade the app points the runtime at the fixed local slot key, so
     * without migration every existing binding would look foreign and be dropped, silently asking
     * the user to sign in to the academic system again. This asserts the record survives with its
     * credentials and snapshot intact and only its attribution stamp rewritten.
     */
    @Test fun legacyOwnerRecordIsAdoptedWithCredentialsAndSnapshotIntact() = runTest {
        val store = Store()
        val seed = runtime(Backend(listOf(term), ::snapshot), store)
        seed.setOwner("2026010401004")
        bind(seed)
        val legacy = store.get(SchedulePersistence.DATA_KEY)
        assertNotNull(legacy)
        assertTrue(legacy!!.contains("\"owner\":\"2026010401004\""))
        // A captured snapshot must survive the migration untouched, not be re-fetched.
        assertTrue(legacy.contains("fixture-course"))
        seed.close()

        // A fresh process points at the slot key, exactly as AppGraph does on startup.
        val runtime = runtime(Backend(listOf(term), ::snapshot), store)
        runtime.setOwner("local-timetable")

        assertEquals("local-timetable", runtime.state.value.owner)
        assertEquals("academic-fixture", runtime.state.value.boundAccount)
        assertNotNull(runtime.state.value.snapshot)
        assertEquals("fixture-course", runtime.state.value.snapshot?.courses?.single()?.id)

        val migrated = store.get(SchedulePersistence.DATA_KEY)
        assertNotNull(migrated)
        // Only the owner stamp changed; every other field, including the secret, is byte-identical.
        assertEquals(legacy.replace("\"owner\":\"2026010401004\"", "\"owner\":\"local-timetable\""), migrated)
        assertTrue(migrated!!.contains("\"password\":\"fixture-password\""))
        runtime.close()
    }

    /** A revoked legacy record must stay dead instead of being revived by migration. */
    @Test fun migrationNeverRevivesARevokedLegacyRecord() = runTest {
        val store = Store()
        val seed = runtime(Backend(listOf(term), ::snapshot), store)
        seed.setOwner("2026010401004")
        bind(seed)
        // Leaving the runtime before cleanup completes leaves a revocation marker behind.
        store.failRemove = true
        assertFalse(seed.unbind())
        assertNotNull(store.get(SchedulePersistence.REVOKED_KEY))
        seed.close()
        store.failRemove = false

        val runtime = runtime(Backend(listOf(term), ::snapshot), store)
        runtime.setOwner("local-timetable")
        assertNull(runtime.state.value.boundAccount)
        assertNull(runtime.state.value.snapshot)
        runtime.close()
    }

    /**
     * A page that opens after the process-start `setOwner` must still see the stored binding.
     *
     * The runtime is pointed at its slot once, so a later visit can find `stored == null` while the
     * record is on disk. Without a re-read the form rendered blank and the confirmed binding looked
     * lost.
     */
    @Test fun reloadFromStorageRecoversABindingThatMemoryNoLongerHolds() = runTest {
        val store = Store()
        val first = runtime(Backend(listOf(term), ::snapshot), store)
        first.setOwner("local-timetable")
        bind(first)
        first.close()

        val reopened = runtime(Backend(listOf(term), ::snapshot), store)
        // Simulate "the page opens later": the owner is set, but nothing was restored in memory.
        reopened.setOwner("local-timetable")
        assertEquals("academic-fixture", reopened.state.value.boundAccount)
        reopened.reloadFromStorage()
        assertEquals("academic-fixture", reopened.state.value.boundAccount)
        assertNotNull(reopened.state.value.snapshot)
        reopened.close()
    }

    /** A pending revocation must not be undone by a reload. */
    @Test fun reloadFromStorageDoesNotReviveARevokedBinding() = runTest {
        val store = Store()
        val first = runtime(Backend(listOf(term), ::snapshot), store)
        first.setOwner("local-timetable")
        bind(first)
        store.failRemove = true
        assertFalse(first.unbind())
        first.close()
        store.failRemove = false

        val reopened = runtime(Backend(listOf(term), ::snapshot), store)
        reopened.setOwner("local-timetable")
        reopened.reloadFromStorage()
        assertNull(reopened.state.value.boundAccount)
        assertNull(reopened.state.value.snapshot)
        reopened.close()
    }

    @Test fun temporaryCampusExpiryRetainsEncryptedBindingButExplicitLogoutDeletesIt() = runTest {
        val store = Store()
        val runtime = runtime(Backend(listOf(term), ::snapshot), store)
        runtime.setOwner("owner-a")
        bind(runtime)
        runtime.setOwner(null)
        assertNotNull(store.get(SchedulePersistence.DATA_KEY))
        assertNull(runtime.state.value.snapshot)
        runtime.setOwner("owner-a")
        assertNotNull(runtime.state.value.snapshot)
        assertTrue(runtime.clearForLogout())
        assertNull(store.get(SchedulePersistence.DATA_KEY))
        runtime.setOwner("owner-a")
        assertNull(runtime.state.value.boundAccount)
        runtime.close()
    }

    @Test fun deletionFailurePersistsRevocationAndNeverRestoresPassword() = runTest {
        val store = Store()
        val native = Native()
        var runtime = runtime(Backend(listOf(term), ::snapshot), store, native)
        runtime.setOwner("owner-a")
        bind(runtime)
        store.failRemove = true
        assertFalse(runtime.unbind())
        assertNull(runtime.state.value.boundAccount)
        assertTrue(runtime.state.value.storageFailure)
        assertNotNull(store.get(SchedulePersistence.REVOKED_KEY))
        runtime.close()
        store.failRemove = false
        runtime = runtime(Backend(listOf(term), ::snapshot), store)
        runtime.setOwner("owner-a")
        assertNull(runtime.state.value.boundAccount)
        runtime.close()
    }

    @Test fun nativeCleanupFailureIsReportedAndDoesNotSkipCredentialRemoval() = runTest {
        val store = Store()
        val native = Native()
        val runtime = runtime(Backend(listOf(term), ::snapshot), store, native)
        runtime.setOwner("owner-a")
        bind(runtime)
        native.clearFailure = true
        assertFalse(runtime.clearForLogout())
        assertNull(store.get(SchedulePersistence.DATA_KEY))
        assertNotNull(runtime.state.value.message)
        runtime.close()
    }

    @Test fun historicalTermsNeverReplaceOrEvictReminderSource() = runTest {
        val history = (1..4).map { ScheduleTerm("history-$it", "合成历史$it") }
        val backend = Backend(listOf(term) + history, ::snapshot)
        val native = Native()
        val runtime = runtime(backend, native = native)
        runtime.setOwner("owner-a")
        bind(runtime)
        for (old in history) runtime.selectTerm(old.id)
        assertEquals(history.last().id, runtime.state.value.snapshot?.term?.id)
        assertEquals(term.id, runtime.state.value.sourceSnapshot?.term?.id)
        assertEquals(term.id, native.publications.last().snapshot?.term?.id)
        runtime.close()
    }

    @Test fun periodCalibrationAndRemindersUseOneValidatedSeed() = runTest {
        val native = Native()
        val runtime = runtime(Backend(listOf(term), ::snapshot), native = native)
        runtime.setOwner("owner-a")
        bind(runtime)
        val original = runtime.state.value.periods
        assertFalse(runtime.updatePeriods(original.dropLast(1)))
        assertEquals(original, runtime.state.value.periods)
        val changed = original.map { if (it.number == 1) it.copy(start = "08:01") else it }
        assertTrue(runtime.updatePeriods(changed))
        runtime.setReminders(true)
        assertEquals(changed, native.publications.last().periods)
        assertTrue(native.publications.last().remindersEnabled)
        assertEquals(10, native.publications.last().reminderLeadMinutes)
        runtime.close()
    }

    @Test fun lateExpiredReplyNeverStartsOldAuthenticationOrMutatesNewOwner() = runTest {
        val backend = Backend(listOf(term), ::snapshot)
        val runtime = runtime(backend)
        runtime.setOwner("owner-a")
        bind(runtime)
        val authBefore = backend.authCalls
        backend.fetchGate = CompletableDeferred()
        backend.ignoreCancellation = true
        backend.expireNext = true
        val old = backgroundScope.launch { runtime.refresh() }
        runCurrent()
        runtime.setOwner("owner-b")
        backend.fetchGate!!.complete(Unit)
        old.join()
        assertEquals(authBefore, backend.authCalls)
        // The binding follows the slot rather than the campus session, so it survives the switch.
        assertEquals("owner-b", runtime.state.value.owner)
        assertFalse(runtime.state.value.reauthenticating)
        runtime.close()
    }

    @Test fun explicitLogoutAfterTemporaryCampusExpiryStillDeletesBinding() = runTest {
        val store = Store()
        val runtime = runtime(Backend(listOf(term), ::snapshot), store)
        runtime.setOwner("owner-a")
        bind(runtime)
        runtime.setOwner(null)
        assertTrue(runtime.clearForLogout())
        assertNull(store.get(SchedulePersistence.DATA_KEY))
        runtime.setOwner("owner-a")
        assertNull(runtime.state.value.boundAccount)
        runtime.close()
    }

    @Test fun failedLogoutCanBeRetriedWithoutRestoringCampusSession() = runTest {
        val store = Store()
        val runtime = runtime(Backend(listOf(term), ::snapshot), store)
        runtime.setOwner("owner-a")
        bind(runtime)
        store.failRemove = true
        assertFalse(runtime.clearForLogout())
        assertNotNull(store.get(SchedulePersistence.DATA_KEY))
        store.failRemove = false
        assertTrue(runtime.clearForLogout())
        assertNull(store.get(SchedulePersistence.DATA_KEY))
        runtime.close()
    }

    @Test fun explicitRebindAcknowledgesRevocationInOneAtomicDataWrite() = runTest {
        val store = Store()
        var runtime = runtime(Backend(listOf(term), ::snapshot), store)
        runtime.setOwner("owner-a")
        bind(runtime)
        store.failRemove = true
        assertFalse(runtime.unbind())
        runtime.close()
        runtime = runtime(Backend(listOf(term), ::snapshot), store)
        runtime.setOwner("owner-a") // Persisted revocation blocks the old binding after restart.
        assertNull(runtime.state.value.boundAccount)
        assertTrue(runtime.verifyBinding("new-fixture", "new-fixture-password"))
        // Removal still fails, but confirmation never needs a separate marker deletion.
        assertTrue(runtime.confirmBinding())
        runtime.close()
        store.failRemove = false
        runtime = runtime(Backend(listOf(term), ::snapshot), store)
        runtime.setOwner("owner-a")
        assertEquals("new-fixture", runtime.state.value.boundAccount)
        assertNotNull(runtime.state.value.snapshot)
        runtime.close()
    }

    @Test fun rolloverDoesNotMistakeHistoricalManualRefreshForTheNewDefaultTarget() = runTest {
        val native = Native()
        val backend = Backend(listOf(term), ::snapshot)
        val runtime = runtime(backend, native = native)
        runtime.setOwner("owner-a")
        bind(runtime)
        val next = ScheduleTerm("2026-2027-2", "合成新学期", true)
        backend.terms = listOf(term.copy(isDefault = false), next)
        val gate = CompletableDeferred<Unit>()
        backend.fetchGate = gate
        val automatic = async { runtime.onForeground() }
        runCurrent()
        val manual = async { runtime.refresh(term.id) }
        runCurrent()
        gate.complete(Unit)
        automatic.await()
        manual.await()
        assertEquals(3, backend.fetchCalls) // Initial bind, new default, and one coalesced historical read.
        assertEquals(term.id, runtime.state.value.snapshot?.term?.id)
        assertEquals(next.id, native.publications.last().snapshot?.term?.id)
        runtime.close()
    }

    @Test fun defaultSemesterRolloverRefreshesNativeSourceWithoutMovingHistoricalView() = runTest {
        var clock = start
        val native = Native()
        val backend = Backend(listOf(term), ::snapshot)
        val runtime = runtime(backend, native = native, now = { clock })
        runtime.setOwner("owner-a")
        bind(runtime)
        val next = ScheduleTerm("2026-2027-2", "合成新学期", true)
        backend.terms = listOf(term.copy(isDefault = false), next)
        clock += 86_400_000L
        val before = backend.fetchCalls
        runtime.onForeground()
        assertEquals(before + 2, backend.fetchCalls) // New default source plus retained historical view.
        assertEquals(term.id, runtime.state.value.snapshot?.term?.id)
        assertEquals(next.id, runtime.state.value.sourceSnapshot?.term?.id)
        assertEquals(next.id, native.publications.last().snapshot?.term?.id)
        assertEquals(ScheduleNativeStatus.CACHED, native.publications.last().status)
        runtime.onForeground()
        assertEquals(before + 2, backend.fetchCalls)
        runtime.close()
    }

    @Test fun nativeDeliveryFailureDoesNotMisreportCommittedPeriodsAsUnsaved() = runTest {
        val store = Store()
        val native = Native()
        val runtime = runtime(Backend(listOf(term), ::snapshot), store, native)
        runtime.setOwner("owner-a")
        bind(runtime)
        val changed = runtime.state.value.periods.map { if (it.number == 1) it.copy(start = "08:01") else it }
        native.rejectPublication = true
        assertTrue(runtime.updatePeriods(changed))
        assertEquals(changed, runtime.state.value.periods)
        assertNotNull(runtime.state.value.message)
        runtime.close()
        val restored = runtime(Backend(listOf(term), ::snapshot), store)
        restored.setOwner("owner-a")
        assertEquals(changed, restored.state.value.periods)
        restored.close()
    }

    @Test fun failedUnbindNeverResurrectsOldCredentialsWhenStorageRecovers() = runTest {
        val store = Store()
        val backend = Backend(listOf(term), ::snapshot)
        val runtime = runtime(backend, store)
        runtime.setOwner("owner-a")
        bind(runtime)
        val calls = backend.fetchCalls
        store.failPut = true; store.failRemove = true
        assertFalse(runtime.unbind())
        assertNull(runtime.state.value.boundAccount)
        store.failPut = false; store.failRemove = false
        runtime.onForeground()
        assertNull(runtime.state.value.boundAccount)
        assertNull(store.get(SchedulePersistence.DATA_KEY))
        assertFalse(runtime.state.value.storageFailure)
        assertEquals(calls, backend.fetchCalls)
        runtime.close()
    }

    @Test fun markerOnlyUnbindFailureRetriesDeletionBeforeClearingError() = runTest {
        val store = Store()
        val runtime = runtime(Backend(listOf(term), ::snapshot), store)
        runtime.setOwner("owner-a")
        bind(runtime)
        store.failRemove = true
        assertFalse(runtime.unbind())
        runtime.onForeground()
        assertTrue(runtime.state.value.storageFailure)
        assertNotNull(store.get(SchedulePersistence.DATA_KEY))
        store.failRemove = false
        runtime.onForeground()
        assertNull(store.get(SchedulePersistence.DATA_KEY))
        assertNull(runtime.state.value.boundAccount)
        assertFalse(runtime.state.value.storageFailure)
        runtime.close()
    }

    @Test fun foregroundCanRecoverInitiallyUnreadableStoreWithoutConfirmingABinding() = runTest {
        val store = Store()
        store.failGet = true
        val runtime = runtime(Backend(listOf(term), ::snapshot), store)
        runtime.setOwner("owner-a")
        assertTrue(runtime.state.value.storageFailure)
        store.failGet = false
        runtime.onForeground()
        assertFalse(runtime.state.value.storageFailure)
        assertNull(runtime.state.value.boundAccount)
        assertTrue(runtime.verifyBinding("academic-fixture", "fixture-password"))
        runtime.close()
    }

    @Test fun unresolvedDefaultDailyAttemptMigratesToCanonicalTerm() = runTest {
        val backend = Backend(listOf(term), ::snapshot)
        backend.fetchFailure = AcademicNetworkException()
        val runtime = runtime(backend)
        runtime.setOwner("owner-a")
        bind(runtime)
        assertNull(runtime.state.value.snapshot)
        backend.fetchFailure = null
        runtime.onForeground()
        val calls = backend.fetchCalls
        runtime.onForeground()
        assertEquals(calls, backend.fetchCalls)
        assertNotNull(runtime.state.value.snapshot)
        runtime.close()
    }

    @Test fun dailyAttemptLedgerIsIndependentOfThreeSnapshotSlots() = runTest {
        val history = (1..3).map { ScheduleTerm("history-$it", "合成历史$it") }
        val backend = Backend(listOf(term) + history, ::snapshot)
        val runtime = runtime(backend)
        runtime.setOwner("owner-a")
        bind(runtime)
        runtime.onForeground()
        for (old in history) { runtime.selectTerm(old.id); runtime.onForeground() }
        runtime.selectTerm(term.id)
        val calls = backend.fetchCalls
        runtime.onForeground()
        assertEquals(calls, backend.fetchCalls)
        runtime.close()
    }

    @Test fun delayedHistoryResponseCannotEvictCurrentlyVisibleCachedSemester() = runTest {
        val history = (1..3).map { ScheduleTerm("history-$it", "合成历史$it") }
        val backend = Backend(listOf(term) + history, ::snapshot)
        val runtime = runtime(backend)
        runtime.setOwner("owner-a")
        bind(runtime)
        runtime.selectTerm(history[0].id)
        runtime.selectTerm(history[1].id)
        backend.fetchGate = CompletableDeferred()
        val pending = backgroundScope.launch { runtime.selectTerm(history[2].id) }
        runCurrent()
        runtime.selectTerm(history[0].id)
        backend.fetchGate!!.complete(Unit)
        pending.join()
        assertEquals(history[0].id, runtime.state.value.snapshot?.term?.id)
        assertEquals(term.id, runtime.state.value.sourceSnapshot?.term?.id)
        runtime.close()
    }

    @Test fun calendarNetworkFailureRetainsHealthyDatedSnapshotAndItsAge() = runTest {
        val backend = Backend(listOf(term), ::snapshot)
        val native = Native()
        val runtime = runtime(backend, native = native)
        runtime.setOwner("owner-a")
        bind(runtime)
        val healthy = runtime.state.value.snapshot
        backend.snapshot = { snapshot(it).copy(weekMondays = emptyMap(), warnings = listOf("CALENDAR_UNAVAILABLE")) }
        runtime.refresh()
        assertSame(healthy, runtime.state.value.snapshot)
        assertEquals(healthy, native.publications.last().snapshot)
        runtime.close()
    }

    @Test fun sourceConstructionFailureLeavesHealthyCacheAndClearsBusyState() = runTest {
        val store = Store()
        val initial = runtime(Backend(listOf(term), ::snapshot), store)
        initial.setOwner("owner-a")
        bind(initial)
        initial.close()
        val runtime = ScheduleRuntime(backgroundScope, store, { throw IllegalStateException("fixture construction failure") }, Native(), { start })
        runtime.setOwner("owner-a")
        runtime.refresh()
        assertFalse(runtime.state.value.busy)
        assertNotNull(runtime.state.value.snapshot)
        assertNotNull(runtime.state.value.message)
        runtime.close()
    }
}

/**
 * The nightly closed window (23:00–06:00 UTC+8) as the runtime sees it.
 *
 * The policy contract these cases pin: a closed window is not a credential problem, so it must
 * (a) never set `needsCredentials`, (b) never overwrite or drop the healthy cache, (c) still publish
 * that cache to the native side, and (d) not spend the day's single automatic attempt — including
 * when the window closes after the attempt marker was already written.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleRuntimeServiceHoursTest {
    private val term = ScheduleTerm("2026-2027-1", "合成学期", true)
    private fun snapshot(term: ScheduleTerm = this.term) = ScheduleSnapshot(term,
        listOf(ScheduleCourse("fixture-course", "合成课程", dayOfWeek = 4, periods = listOf(1, 2), weeks = listOf(1))),
        weekMondays = mapOf(1 to "2026-10-26"))
    private fun millis(value: String) = Instant.parse(value).toEpochMilliseconds()
    /** 10:00 school time: open. */
    private val daytime = millis("2026-12-05T02:00:00Z")
    /** 23:30 school time: closed. */
    private val night = millis("2026-12-05T15:30:00Z")
    /** 05:59:59.999 school time: still closed, the last instant of the window. */
    private val justBeforeSix = millis("2026-12-05T21:59:59.999Z")
    /** 06:00 school time: open again. */
    private val six = millis("2026-12-05T22:00:00Z")

    private class Backend(var terms: List<ScheduleTerm>, var snapshot: (ScheduleTerm) -> ScheduleSnapshot) {
        var authCalls = 0
        var fetchCalls = 0
        var authMaintenance = false
        var fetchMaintenance = false
        var fetchFailure: Exception? = null
        fun source() = object : AcademicSource {
            override suspend fun authenticate(account: String, password: String): AcademicIdentity {
                authCalls++
                if (authMaintenance) throw AcademicMaintenanceException()
                return AcademicIdentity(account)
            }
            override suspend fun terms(): List<ScheduleTerm> = terms
            override suspend fun fetch(term: ScheduleTerm): ScheduleSnapshot {
                fetchCalls++
                if (fetchMaintenance) throw AcademicMaintenanceException()
                fetchFailure?.let { throw it }
                return snapshot(term)
            }
            override fun close() = Unit
        }
    }
    private class Native : ScheduleNativeBridge {
        override val supported = true
        override val capabilities = MutableStateFlow(ScheduleNativeCapabilities(supported = true))
        override val openRequests = MutableStateFlow<ScheduleNativeOpenRequest?>(null)
        var lease: String? = null
        val publications = mutableListOf<ScheduleNativePublication>()
        override fun refreshCapabilities() = Unit
        override fun requestNotificationPermission() = true
        override fun openNotificationSettings() = true
        override fun openExactAlarmSettings() = true
        override fun openBatteryOptimizationSettings() = true
        override fun openPromotedNotificationSettings() = true
        override fun requestPinWidget(kind: ScheduleWidgetKind) = true
        override fun publish(publication: ScheduleNativePublication): Boolean {
            if (publication.ownerRevision != lease) return false
            publications += publication
            return true
        }
        override fun clear(status: ScheduleNativeStatus, ownerRevision: String?) { lease = ownerRevision }
        override fun consumeOpenRequest() { openRequests.value = null }
        override fun close() = Unit
    }
    private fun TestScope.runtime(backend: Backend, store: KeyValueStore = MemoryKeyValueStore(),
        native: Native = Native(), now: () -> Long = { daytime }) =
        ScheduleRuntime(backgroundScope, store, backend::source, native, now)

    private suspend fun bind(runtime: ScheduleRuntime) {
        assertTrue(runtime.verifyBinding("academic-fixture", "fixture-password"))
        assertTrue(runtime.confirmBinding())
    }

    @Test fun foregroundInTheWindowPublishesTheCacheWithoutAnyVerificationOrSync() = runTest {
        val backend = Backend(listOf(term), ::snapshot)
        val store = MemoryKeyValueStore()
        val native = Native()
        var clock = daytime
        val runtime = runtime(backend, store, native) { clock }
        runtime.setOwner("owner-a")
        bind(runtime)
        clock = night
        val fetches = backend.fetchCalls
        val auths = backend.authCalls
        runtime.onForeground()
        assertEquals(fetches, backend.fetchCalls, "No timetable read may start inside the window")
        assertEquals(auths, backend.authCalls, "No login may start inside the window")
        // The cached timetable is still delivered, and the state explains why it is the cached one.
        assertEquals(ScheduleNativeStatus.CACHED, native.publications.last().status)
        assertNotNull(runtime.state.value.snapshot)
        assertTrue(runtime.state.value.serviceClosed)
        assertFalse(runtime.state.value.needsCredentials)
        assertNull(runtime.state.value.message)
        runtime.close()
    }

    @Test fun coldStartSelectsCachedTermsAndPublishesLocalReminderEditsWithoutRequests() = runTest {
        val historical = ScheduleTerm("2025-2026-2", "合成历史学期", false)
        val uncached = ScheduleTerm("2025-2026-1", "未缓存的合成学期", false)
        val terms = listOf(term, historical, uncached)
        val store = MemoryKeyValueStore()
        val initial = runtime(Backend(terms, ::snapshot), store)
        initial.setOwner("owner-a")
        bind(initial)
        initial.selectTerm(historical.id)
        assertEquals(historical.id, initial.state.value.snapshot?.term?.id)
        initial.close()

        val backend = Backend(terms, ::snapshot)
        val native = Native()
        val offline = runtime(backend, store, native) { night }
        offline.setOwner("owner-a")
        assertTrue(offline.state.value.serviceClosed)
        assertEquals(historical.id, offline.state.value.snapshot?.term?.id)
        assertEquals(ScheduleNativeStatus.CACHED, native.publications.last().status)
        assertEquals(term.id, native.publications.last().snapshot?.term?.id)
        offline.selectTerm(uncached.id)
        assertNull(offline.state.value.snapshot)
        assertEquals(term.id, offline.state.value.sourceSnapshot?.term?.id)
        offline.selectTerm(historical.id)
        assertEquals(historical.id, offline.state.value.snapshot?.term?.id)
        offline.setReminders(enabled = true, leadMinutes = 25)
        assertTrue(offline.setCapsuleLongText(true))
        assertTrue(native.publications.last().remindersEnabled)
        assertEquals(25, native.publications.last().reminderLeadMinutes)
        assertTrue(native.publications.last().capsuleLongText)
        assertEquals(ScheduleNativeStatus.CACHED, native.publications.last().status)
        assertEquals(term.id, native.publications.last().snapshot?.term?.id)
        assertTrue(SchedulePersistence(store).peek()?.dailyAttempts.orEmpty().isEmpty())
        assertEquals(0, backend.authCalls)
        assertEquals(0, backend.fetchCalls)
        offline.close()
    }

    @Test fun theWindowDoesNotSpendTheDailyAttemptSoTheDayStillSyncsAfterSix() = runTest {
        val backend = Backend(listOf(term), ::snapshot)
        val store = MemoryKeyValueStore()
        var clock = daytime
        val runtime = runtime(backend, store) { clock }
        // Binding itself starts no automatic sync, so the ledger is still empty when night falls.
        runtime.setOwner("owner-a")
        bind(runtime)
        assertEquals(emptyMap<String, String>(), SchedulePersistence(store).peek()?.dailyAttempts.orEmpty())
        val fetches = backend.fetchCalls
        clock = night
        repeat(3) { runtime.onForeground() }
        assertEquals(fetches, backend.fetchCalls, "No sync may start inside the window")
        // The guarantee: a closed window writes no attempt marker at all, so nothing is consumed.
        assertEquals(emptyMap<String, String>(), SchedulePersistence(store).peek()?.dailyAttempts.orEmpty(),
            "A closed window must not record an attempt")
        // Reopening serves the timetable again.
        clock = six
        runtime.onForeground()
        assertEquals(fetches + 1, backend.fetchCalls)
        assertFalse(runtime.state.value.serviceClosed)
        runtime.close()
    }

    @Test fun theLastInstantOfTheWindowIsStillClosedAndTheFirstOpenInstantSyncs() = runTest {
        val backend = Backend(listOf(term), ::snapshot)
        var clock = daytime
        val runtime = runtime(backend) { clock }
        runtime.setOwner("owner-a")
        bind(runtime)
        val fetches = backend.fetchCalls
        clock = justBeforeSix
        runtime.onForeground()
        assertEquals(fetches, backend.fetchCalls)
        assertTrue(runtime.state.value.serviceClosed)
        clock = six
        runtime.onForeground()
        assertEquals(fetches + 1, backend.fetchCalls)
        runtime.close()
    }

    @Test fun aWindowThatClosesMidFlightLeavesNoCredentialErrorAndKeepsTheCache() = runTest {
        val backend = Backend(listOf(term), ::snapshot)
        val native = Native()
        var clock = daytime
        val runtime = runtime(backend, native = native) { clock }
        runtime.setOwner("owner-a")
        bind(runtime)
        val healthy = runtime.state.value.snapshot
        assertNotNull(healthy)
        // The call passes the runtime's own open check at 10:00, so the attempt is really made;
        // the source then refuses it with the window (the service shut while the call was in flight).
        backend.fetchMaintenance = true
        runtime.refresh()
        assertEquals(healthy, runtime.state.value.snapshot, "The healthy cache must survive the refusal")
        assertFalse(runtime.state.value.needsCredentials, "A closed window is never a credential problem")
        assertTrue(runtime.state.value.serviceClosed)
        assertNotEquals(AppText.Schedule.CREDENTIALS_REQUIRED, runtime.state.value.message)
        assertNull(runtime.state.value.message)
        assertEquals(healthy, native.publications.last().snapshot)
        assertEquals(ScheduleNativeStatus.CACHED, native.publications.last().status)
        runtime.close()
    }

    @Test fun aWindowThatClosesBeforeTheCallStartsNeverReachesTheSource() = runTest {
        val backend = Backend(listOf(term), ::snapshot)
        val native = Native()
        var clock = daytime
        val runtime = runtime(backend, native = native) { clock }
        runtime.setOwner("owner-a")
        bind(runtime)
        val healthy = runtime.state.value.snapshot
        clock = night
        val fetches = backend.fetchCalls
        runtime.refresh()
        // Refused locally: the runtime's own check fires before any source call, and the cache is
        // still what the native side shows.
        assertEquals(fetches, backend.fetchCalls)
        assertEquals(healthy, runtime.state.value.snapshot)
        assertTrue(runtime.state.value.serviceClosed)
        assertFalse(runtime.state.value.needsCredentials)
        assertEquals(healthy, native.publications.last().snapshot)
        runtime.close()
    }

    @Test fun aMidFlightRefusalLeavesNoDailyAttemptRecordedForThatTerm() = runTest {
        val backend = Backend(listOf(term), ::snapshot)
        val store = MemoryKeyValueStore()
        var clock = daytime
        val runtime = runtime(backend, store) { clock }
        runtime.setOwner("owner-a")
        bind(runtime)
        val fetches = backend.fetchCalls
        // The foreground check passes at 10:00 and today's attempt marker is written; the service
        // then refuses the read with the window, i.e. it shut after the marker. Nothing was sent.
        backend.fetchMaintenance = true
        runtime.onForeground()
        assertEquals(fetches + 1, backend.fetchCalls, "The attempt was made and refused by the window")
        assertTrue(runtime.state.value.serviceClosed)
        // The ledger must not claim an attempt that never reached the service: on a real failure it
        // deliberately stays (that is what stops a resume loop), on a closed window it does not.
        val ledger = SchedulePersistence(store).peek()?.dailyAttempts.orEmpty()
        assertTrue(ledger.isEmpty(), "A window refusal must not consume the day's attempt")
        backend.fetchMaintenance = false
        runtime.onForeground()
        assertEquals(fetches + 2, backend.fetchCalls)
        assertEquals(1, backend.authCalls, "Maintenance did not expire the working session")
        runtime.close()
    }

    @Test fun aRealFailureStillKeepsItsDailyAttemptSoResumeCannotLoop() = runTest {
        // The counterpart guard: only the window is refunded; an ordinary failure still costs the day.
        val backend = Backend(listOf(term), ::snapshot)
        val store = MemoryKeyValueStore()
        val runtime = runtime(backend, store) { daytime }
        runtime.setOwner("owner-a")
        bind(runtime)
        backend.fetchFailure = AcademicNetworkException()
        runtime.onForeground()
        val calls = backend.fetchCalls
        runtime.onForeground()
        assertEquals(calls, backend.fetchCalls, "An ordinary failure must not be retried automatically")
        assertNotEquals(emptyMap<String, String>(), SchedulePersistence(store).peek()?.dailyAttempts.orEmpty())
        runtime.close()
    }

    @Test fun verificationInTheWindowKeepsThePreviousBindingAndNeverSaysTheInputWasWrong() = runTest {
        val store = MemoryKeyValueStore()
        val backend = Backend(listOf(term), ::snapshot)
        var clock = daytime
        var runtime = runtime(backend, store) { clock }
        runtime.setOwner("owner-a")
        bind(runtime)
        val boundAccount = runtime.state.value.boundAccount
        runtime.close()

        clock = night
        runtime = runtime(backend, store) { clock }
        runtime.setOwner("owner-a")
        val auths = backend.authCalls
        assertFalse(runtime.verifyBinding("other-fixture", "other-fixture-password"))
        // Refused before any authentication: a test-connection tap after 23:00 costs nothing and
        // never runs the credential check.
        assertEquals(auths, backend.authCalls)
        assertTrue(runtime.state.value.serviceClosed)
        assertFalse(runtime.state.value.needsCredentials)
        assertNull(runtime.state.value.message)
        assertNotEquals(AppText.Schedule.VERIFY_FAILED, runtime.state.value.message)
        // The committed binding is untouched and still readable from the cache.
        assertEquals(boundAccount, runtime.state.value.boundAccount)
        assertEquals("fixture-course", runtime.state.value.snapshot?.courses?.single()?.id)
        assertFalse(runtime.confirmBinding())
        runtime.close()
    }

    @Test fun aVerificationRefusedByTheWindowAfterTheCallStartedStillKeepsTheBinding() = runTest {
        // The runtime's own check passes at 10:00; the source then reports the window, which is the
        // genuinely "mid-flight" case for a test connection.
        val store = MemoryKeyValueStore()
        val backend = Backend(listOf(term), ::snapshot)
        var clock = daytime
        var runtime = runtime(backend, store) { clock }
        runtime.setOwner("owner-a")
        bind(runtime)
        val boundAccount = runtime.state.value.boundAccount
        runtime.close()

        runtime = runtime(backend, store) { clock }
        runtime.setOwner("owner-a")
        backend.authMaintenance = true
        assertFalse(runtime.verifyBinding("other-fixture", "other-fixture-password"))
        assertTrue(backend.authCalls > 0)
        assertTrue(runtime.state.value.serviceClosed)
        assertFalse(runtime.state.value.needsCredentials)
        assertNull(runtime.state.value.message)
        assertEquals(boundAccount, runtime.state.value.boundAccount)
        runtime.close()
    }

    @Test fun aWindowRefusalNeverErasesTheNativePublicationOfTheHealthyTerm() = runTest {
        val backend = Backend(listOf(term), ::snapshot)
        val native = Native()
        var clock = daytime
        val runtime = runtime(backend, native = native) { clock }
        runtime.setOwner("owner-a")
        bind(runtime)
        val ready = native.publications.last()
        assertEquals(ScheduleNativeStatus.READY, ready.status)
        clock = night
        backend.authMaintenance = true
        runtime.refresh()
        // Republished as CACHED, carrying exactly the same timetable and source term.
        val cached = native.publications.last()
        assertEquals(ScheduleNativeStatus.CACHED, cached.status)
        assertEquals(ready.snapshot, cached.snapshot)
        runtime.close()
    }
}
