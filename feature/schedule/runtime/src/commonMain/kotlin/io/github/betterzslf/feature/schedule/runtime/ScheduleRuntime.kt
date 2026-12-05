@file:OptIn(kotlin.uuid.ExperimentalUuidApi::class)

package io.github.betterzslf.feature.schedule.runtime

import io.github.betterzslf.core.servicehours.SchoolServiceHours
import io.github.betterzslf.core.storage.KeyValueStore
import io.github.betterzslf.core.text.AppText
import io.github.betterzslf.feature.schedule.*
import io.github.betterzslf.platform.*
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.*

/**
 * Application-scoped owner, not a screen-scoped request. All mutations use the app state dispatcher.
 * Cancellation is complemented by owner/account/generation checks at every persistence boundary.
 */
class ScheduleRuntime(
    private val scope: CoroutineScope,
    storage: KeyValueStore,
    private val sourceFactory: () -> AcademicSource,
    val native: ScheduleNativeBridge,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val persistence = SchedulePersistence(storage)
    private val mutableState = MutableStateFlow(ScheduleState())
    val state: StateFlow<ScheduleState> = mutableState.asStateFlow()
    private var stored: StoredSchedule? = null
    // Retain only attribution across a temporary campus 401 or a failed explicit cleanup.
    private var cleanupOwner: String? = null
    private data class CleanupIntent(val owner: String?, val logout: Boolean, val revision: String)
    private var pendingCleanup: CleanupIntent? = null
    private var generation = 0L
    private var verificationGeneration = 0L
    private var bindingAuthorityEpoch = 0L
    private var activeBindingAttempt: ScheduleVerificationAttempt? = null
    private var latestBindingCommit: ScheduleBindingCommit? = null
    private var source: AcademicSource? = null
    private var sourceAuthenticated = false
    private var pending: Verification? = null
    private var verificationRequest: Deferred<Result<AcademicIdentity>>? = null
    private val syncMutex = Mutex()
    private data class SyncResolution(val termId: String, val defaultId: String?)
    private enum class SyncDisposition { ATTEMPTED, CACHE_ONLY }
    private data class SyncResult(val disposition: SyncDisposition, val resolution: SyncResolution?)
    private var sync: Deferred<SyncResult>? = null
    private var syncKey: String? = null
    private var closed = false
    private var revision = Uuid.random().toString()
    val ownerRevision: String get() = revision

    private class Verification(
        val owner: String, val generation: Long, val inputGeneration: Long,
        val account: String, val password: String, val source: AcademicSource,
        val attempt: ScheduleVerificationAttempt,
    ) { override fun toString() = "Verification(<redacted>)" }

    /**
     * Points the runtime at a timetable slot.
     *
     * `owner` is a *slot identifier*, not the campus session id. The timetable is usable without
     * a campus login: the academic system has its own credentials, and the only thing the slot id
     * still does is attribute the stored record so revocation and cleanup stay unambiguous. The
     * app therefore passes a stable local slot key rather than `session.userId`.
     *
     * A null owner means "no slot yet" and is used before any binding exists. Once a record is
     * bound, the runtime keeps that record's own owner even if the slot key changes, so a campus
     * login or logout can never orphan an existing binding.
     */
    fun setOwner(owner: String?, force: Boolean = false) {
        if (closed || (!force && mutableState.value.owner == owner)) return
        if (owner != null) cleanupOwner = owner
        invalidateRequests()
        stored = null
        revision = Uuid.random().toString()
        mutableState.value = ScheduleState(owner = owner)
        if (pendingCleanup != null && !retryPendingCleanup()) return
        val nativeOk = runCatching { native.clear(if (owner == null) ScheduleNativeStatus.UNAUTHENTICATED else ScheduleNativeStatus.UNBOUND, if (owner == null) null else revision) }.isSuccess
        if (owner == null) return
        // Every storage touch below can fail on an unreadable store; the caller must see that as
        // `storageFailure` on the binding prompt, never as a thrown exception.
        val effectiveOwner = try {
            // Adopt a record written when the slot key was still the campus user id, so upgrading
            // users keep the binding they already confirmed instead of signing in again.
            persistence.adoptLegacyOwner(owner)
            // A record already on disk wins over the incoming slot key: the binding it carries is
            // the source of truth for whose credentials and timetable these are. Migration above
            // re-stamped any legacy owner, so a surviving record is this slot's; only a newer
            // revocation can still disqualify it.
            val current = persistence.peek()
            val onDisk = current?.takeIf { persistence.restorable(it.owner) }
            val resolved = onDisk?.owner ?: current?.owner ?: owner
            if (resolved != owner) mutableState.value = mutableState.value.copy(owner = resolved)
            val record = onDisk
            stored = record
            if (record != null) {
                revision = record.bindingRevision
                native.clear(ScheduleNativeStatus.NOT_SYNCED, revision)
                showRecord(record, resetWeek = true)
                // A cold start after 23:00 must say "cache only" straight away instead of looking
                // like it is about to sync: nothing will be sent until the window reopens.
                if (SchoolServiceHours.isCacheOnly(nowMillis())) markServiceClosed()
                publishNative(cached = true)
            } else {
                val prompt = !persistence.hasSeenPrompt(resolved)
                if (prompt) persistence.markPromptSeen(resolved)
                mutableState.value = mutableState.value.copy(showBindingPrompt = prompt)
            }
            if (!nativeOk) nativeFailure()
            resolved
        } catch (_: Exception) {
            mutableState.value = ScheduleState(owner = owner, storageFailure = true, message = AppText.Schedule.STORAGE_FAILURE)
            return
        }
        if (effectiveOwner.isEmpty()) return
    }

    fun dismissBindingPrompt() {
        mutableState.value = mutableState.value.copy(showBindingPrompt = false)
    }

    /**
     * Re-reads the slot from storage without disturbing the current session.
     *
     * The runtime is only pointed at its slot once, at process start. After a confirmed binding the
     * page navigates away and comes back to a runtime whose in-memory record may already have been
     * dropped (a failed refresh, a cleanup retry, or simply a later `setOwner` early-return), which
     * left the form blank and looked like the binding had not been saved. Callers that are about to
     * show the binding form or the timetable can ask for one cheap re-read instead of relying on
     * process-start state.
     */
    fun reloadFromStorage() {
        val owner = mutableState.value.owner ?: return
        if (closed) return
        if (stored != null) return
        val record = try {
            persistence.adoptLegacyOwner(owner)
            persistence.peek()?.takeIf { persistence.restorable(it.owner) }
        } catch (e: Exception) {
            mutableState.value = mutableState.value.copy(storageFailure = true, message = AppText.Schedule.STORAGE_FAILURE)
            return
        }
        if (record == null) return
        retireBindingAuthority()
        cancelVerification()
        stored = record
        revision = record.bindingRevision
        showRecord(record)
    }
    fun courseIdForOccurrence(id: String): String? {
        val record = stored ?: return null
        val snapshot = record.snapshots.firstOrNull { it.term.id == record.sourceTermId } ?: return null
        val now = nowMillis()
        return scheduleOccurrences(snapshot, record.periods, now - 7L * 86_400_000, now + 14L * 86_400_000)
            .firstOrNull { it.id == id }?.courseId
    }

    /** A passive capture never claims a page or cancels another page's verification. */
    fun captureBindingLease(): ScheduleBindingLease? {
        val owner = mutableState.value.owner ?: return null
        if (closed || pendingCleanup != null || mutableState.value.storageFailure) return null
        return ScheduleBindingLease(this, bindingAuthorityEpoch, generation, owner, revision)
    }

    fun isBindingLeaseCurrent(lease: ScheduleBindingLease): Boolean =
        lease.runtime === this && lease.epoch == bindingAuthorityEpoch && lease.revision == revision &&
            pendingCleanup == null && !mutableState.value.storageFailure && isCurrent(lease.owner, lease.generation)

    /** The caller receives its cancellation handle synchronously, before authentication can suspend. */
    fun beginBindingVerification(lease: ScheduleBindingLease): ScheduleVerificationAttempt? {
        if (!isBindingLeaseCurrent(lease)) return null
        cancelVerification()
        return ScheduleVerificationAttempt(this, bindingAuthorityEpoch, generation, verificationGeneration, lease.owner)
            .also { activeBindingAttempt = it }
    }

    fun cancelBindingVerification(attempt: ScheduleVerificationAttempt) {
        if (!isBindingAttemptCurrent(attempt) || attempt.phase == ScheduleVerificationPhase.COMMITTED) return
        cancelVerification()
    }

    fun cancelVerification() {
        activeBindingAttempt?.phase = ScheduleVerificationPhase.RETIRED
        activeBindingAttempt = null
        latestBindingCommit = null
        verificationGeneration++
        verificationRequest?.cancel()
        verificationRequest = null
        runCatching { pending?.source?.close() }
        pending = null
        mutableState.value = mutableState.value.copy(verifiedAccount = null, verifying = false)
    }

    suspend fun verifyBinding(account: String, password: String): Boolean {
        val lease = captureBindingLease() ?: return false
        val attempt = beginBindingVerification(lease) ?: return false
        return verifyBinding(attempt, account, password)
    }

    suspend fun verifyBinding(attempt: ScheduleVerificationAttempt, account: String, password: String): Boolean {
        if (!isBindingAttemptCurrent(attempt) || attempt.phase != ScheduleVerificationPhase.CREATED) return false
        attempt.phase = ScheduleVerificationPhase.VERIFYING
        return verifyBindingCore(attempt, account, password)
    }

    private suspend fun verifyBindingCore(attempt: ScheduleVerificationAttempt, account: String, password: String): Boolean {
        // A slot id is all this needs. It deliberately does not consult any campus session: the
        // academic system authenticates with its own credentials.
        val owner = attempt.owner
        val ticket = attempt.generation
        val inputTicket = attempt.inputGeneration
        if (SchoolServiceHours.isCacheOnly(nowMillis())) {
            attempt.phase = ScheduleVerificationPhase.FAILED
            markServiceClosed()
            return false
        }
        clearServiceClosed()
        if (closed || account.isBlank() || account.length > 128 || password.isEmpty() || password.length > 512) {
            attempt.phase = ScheduleVerificationPhase.FAILED
            mutableState.value = mutableState.value.copy(message = AppText.Schedule.VERIFY_FAILED)
            return false
        }
        val candidate = try { sourceFactory() } catch (_: Exception) {
            attempt.phase = ScheduleVerificationPhase.FAILED
            mutableState.value = mutableState.value.copy(message = AppText.Schedule.VERIFY_FAILED)
            return false
        }
        var retained = false
        val request = scope.async(start = CoroutineStart.LAZY) {
            try {
                ensureServiceOpen()
                Result.success(candidate.authenticate(account.trim(), password))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
        }
        verificationRequest = request
        mutableState.value = mutableState.value.copy(verifying = true, message = null)
        try {
            request.start()
            val result = request.await()
            if (!isBindingAttemptCurrent(attempt)) return false
            val identity = result.getOrThrow()
            check(identity.account == account.trim())
            pending = Verification(owner, ticket, inputTicket, account.trim(), password, candidate, attempt)
            attempt.phase = ScheduleVerificationPhase.VERIFIED
            retained = true
            mutableState.value = mutableState.value.copy(verifiedAccount = account.trim(), verifying = false)
            return true
        } catch (cancelled: CancellationException) {
            if (!isBindingAttemptCurrent(attempt)) return false
            throw cancelled
        } catch (_: AcademicMaintenanceException) {
            // A closed window is not a rejected credential. Say so, keep any previous binding, and
            // leave the form usable so the user can test again after 06:00 without retyping.
            if (isBindingAttemptCurrent(attempt)) {
                markServiceClosed()
                mutableState.value = mutableState.value.copy(verifying = false)
            }
            return false
        } catch (_: Exception) {
            if (isBindingAttemptCurrent(attempt)) {
                attempt.phase = ScheduleVerificationPhase.FAILED
                mutableState.value = mutableState.value.copy(message = AppText.Schedule.VERIFY_FAILED, verifying = false)
            }
            return false
        } finally {
            if (verificationRequest === request) verificationRequest = null
            if (!retained) { request.cancel(); runCatching { candidate.close() } }
            if (isBindingAttemptCurrent(attempt)) {
                if (!retained) attempt.phase = ScheduleVerificationPhase.FAILED
                mutableState.value = mutableState.value.copy(verifying = false)
            }
        }
    }

    suspend fun confirmBinding(): Boolean {
        val attempt = pending?.attempt ?: return false
        return confirmBinding(attempt) != null
    }

    suspend fun confirmBinding(attempt: ScheduleVerificationAttempt): ScheduleBindingCommit? {
        val candidate = pending ?: return null
        if (candidate.attempt !== attempt || !isBindingAttemptCurrent(attempt) ||
            attempt.phase != ScheduleVerificationPhase.VERIFIED) return null
        return confirmBindingCore(candidate, attempt)
    }

    private suspend fun confirmBindingCore(candidate: Verification, attempt: ScheduleVerificationAttempt): ScheduleBindingCommit? {
        attempt.phase = ScheduleVerificationPhase.CONFIRMING
        val nextRevision = Uuid.random().toString()
        val previous = stored?.takeIf { it.owner == candidate.owner && it.account == candidate.account }
        val candidateRecord = previous?.copy(password = candidate.password, bindingRevision = nextRevision)
            ?: StoredSchedule(owner = candidate.owner, account = candidate.account, password = candidate.password,
                bindingRevision = nextRevision)
        val next = try {
            persistence.save(candidateRecord, newBinding = true)
        } catch (_: Exception) {
            attempt.phase = ScheduleVerificationPhase.VERIFIED
            mutableState.value = mutableState.value.copy(storageFailure = true, message = AppText.Schedule.STORAGE_FAILURE)
            return null
        }
        // Only a committed binding may replace the previous source/record.
        pending = null
        invalidateRequests()
        source = candidate.source
        sourceAuthenticated = true
        stored = next
        revision = next.bindingRevision
        mutableState.value = ScheduleState(owner = next.owner, boundAccount = next.account)
        showRecord(next, resetWeek = true)
        attempt.phase = ScheduleVerificationPhase.COMMITTED
        val commit = ScheduleBindingCommit(this, bindingAuthorityEpoch, generation, next.owner, next.bindingRevision)
        latestBindingCommit = commit
        runCatching { native.clear(ScheduleNativeStatus.NOT_SYNCED, revision) }.onFailure { nativeFailure() }
        publishNative(cached = true)
        refresh()
        return commit // Sync failure is separate from successful credential binding.
    }

    /** Called immediately before a still-mounted page's callback, with no intervening suspension. */
    fun consumeBindingContinuation(commit: ScheduleBindingCommit): Boolean {
        if (commit.runtime !== this || latestBindingCommit !== commit || commit.consumed ||
            commit.epoch != bindingAuthorityEpoch || commit.revision != revision ||
            stored?.bindingRevision != commit.revision || !isCurrent(commit.owner, commit.generation)) return false
        commit.consumed = true
        latestBindingCommit = null
        return true
    }

    private fun isBindingAttemptCurrent(attempt: ScheduleVerificationAttempt): Boolean =
        attempt.runtime === this && activeBindingAttempt === attempt && attempt.epoch == bindingAuthorityEpoch &&
            attempt.inputGeneration == verificationGeneration && isCurrent(attempt.owner, attempt.generation)

    private fun retireBindingAuthority() {
        bindingAuthorityEpoch++
        activeBindingAttempt?.phase = ScheduleVerificationPhase.RETIRED
        activeBindingAttempt = null
        latestBindingCommit = null
    }

    /** Auto and manual requests for the same target share one task; different terms serialize. */
    suspend fun refresh(termId: String? = null) {
        refreshInternal(termId)
    }

    private suspend fun refreshInternal(termId: String?): SyncDisposition {
        val owner = mutableState.value.owner ?: return SyncDisposition.ATTEMPTED
        val ticket = generation
        if (SchoolServiceHours.isCacheOnly(nowMillis())) {
            markServiceClosed()
            publishNative(cached = true)
            return SyncDisposition.CACHE_ONLY
        }
        val initial = stored ?: return SyncDisposition.ATTEMPTED
        val requestedId = termId ?: initial.selectedTermId
        val requestedKey = "$ticket:$requestedId"
        val cachedDefault = initial.terms.singleOrNull { it.isDefault }?.id ?: initial.terms.singleOrNull()?.id
        while (isCurrent(owner, ticket)) {
            var sameTarget = false
            var activeRequested = requestedId
            val task = syncMutex.withLock {
                val active = sync
                if (active != null && !active.isCompleted) {
                    sameTarget = syncKey == requestedKey
                    activeRequested = syncKey?.substringAfter(':').orEmpty()
                    active
                } else {
                    sameTarget = true
                    scope.async(start = CoroutineStart.LAZY) {
                        var resolved: SyncResolution? = null
                        try {
                            performSync(owner, ticket, requestedId) { resolved = it }
                            SyncResult(SyncDisposition.ATTEMPTED, resolved)
                        } catch (_: AcademicMaintenanceException) {
                            if (isCurrent(owner, ticket, initial.account)) {
                                markServiceClosed()
                                publishNative(cached = true)
                            }
                            SyncResult(SyncDisposition.CACHE_ONLY, resolved)
                        }
                    }.also {
                        sync = it
                        syncKey = requestedKey
                        it.start()
                    }
                }
            }
            val result = task.await()
            if (result.disposition == SyncDisposition.CACHE_ONLY) return result.disposition
            val resolved = result.resolution
            val defaultId = resolved?.defaultId ?: cachedDefault
            val wanted = requestedId.ifBlank { defaultId.orEmpty() }
            val actual = resolved?.termId ?: activeRequested.ifBlank { defaultId.orEmpty() }
            if (sameTarget || (wanted.isNotBlank() && wanted == actual)) return result.disposition
        }
        return SyncDisposition.ATTEMPTED
    }

    /**
     * Persistent first-foreground attempt per school day; a failure never turns every resume into a loop.
     *
     * The nightly closed window is deliberately *not* an attempt: nothing is sent, so the day keeps
     * its one automatic sync for after 06:00 instead of spending it on a refusal the service itself
     * would have answered anyway. The cached timetable and its native copy are still published.
     */
    suspend fun onForeground() {
        runCatching { native.refreshCapabilities() }.onFailure { nativeFailure() }
        if (pendingCleanup != null) {
            if (!retryPendingCleanup()) return
            setOwner(mutableState.value.owner, force = true)
        }
        if (mutableState.value.storageFailure && !recoverStorage()) return
        val now = nowMillis()
        val cacheOnly = SchoolServiceHours.isCacheOnly(now)
        if (cacheOnly) markServiceClosed() else clearServiceClosed()
        val current = stored ?: return
        if (!isCurrent(current.owner, generation)) return
        publishNative(cached = true)
        if (cacheOnly) return
        val owner = current.owner
        val ticket = generation
        val date = scheduleSchoolDate(now).toString()
        fun markAttempt(key: String): Boolean {
            val latest = stored ?: return false
            if (!isCurrent(owner, ticket, current.account)) return false
            val validIds = latest.terms.map { it.id }.toSet() + "default" + key
            val attempts = latest.dailyAttempts.filter { (id, day) -> id != key && day == date && id in validIds } + (key to date)
            return save(latest.copy(dailyAttempts = attempts), owner, ticket, current.account)
        }
        fun refundAttempt(key: String) {
            // Refund only this operation's marker, never a newer binding or another day's attempt.
            val latest = stored ?: return
            if (latest.dailyAttempts[key] == date) {
                save(latest.copy(dailyAttempts = latest.dailyAttempts - key), owner, ticket, current.account)
            }
        }
        // Resolve the server's current semester daily even while the user is browsing history.
        // The default alias migrates to the canonical returned term at the same commit boundary.
        val sourceKey = current.sourceTermId.ifBlank { "default" }
        if (current.dailyAttempts[sourceKey] != date && current.dailyAttempts["default"] != date) {
            if (!markAttempt("default")) return
            if (refreshInternal("") == SyncDisposition.CACHE_ONLY) {
                refundAttempt("default")
                return
            }
        }
        val latest = stored ?: return
        if (!isCurrent(owner, ticket, current.account) || mutableState.value.needsCredentials) return
        val selected = latest.selectedTermId
        if (selected.isNotBlank() && selected != latest.sourceTermId && latest.dailyAttempts[selected] != date) {
            if (SchoolServiceHours.isCacheOnly(nowMillis())) {
                markServiceClosed()
                return
            }
            if (!markAttempt(selected)) return
            if (refreshInternal(selected) == SyncDisposition.CACHE_ONLY) refundAttempt(selected)
        }
    }

    fun selectWeek(week: Int) {
        if (week !in 0..99) return
        mutableState.value = mutableState.value.copy(selectedWeek = week)
    }

    suspend fun selectTerm(id: String) {
        val current = stored ?: return
        if (current.terms.none { it.id == id }) return
        val next = current.copy(selectedTermId = id)
        if (!save(next)) return
        showRecord(next, resetWeek = true)
        if (next.snapshots.none { it.term.id == id }) refresh(id)
    }

    suspend fun setReminders(enabled: Boolean, leadMinutes: Int = 10) {
        val current = stored ?: return
        if (!native.supported || leadMinutes !in 0..120) return
        if (save(current.copy(remindersEnabled = enabled, reminderLeadMinutes = leadMinutes))) {
            showRecord(stored!!)
            publishNative(cached = true)
        }
    }

    /**
     * Switch the vendor capsule between the short minute count and the course-name phrase.
     *
     * Republishing is deliberate: the pill is drawn from the notification's extras, so the change
     * only becomes visible after the card is posted again.
     */
    /**
     * Switch the vendor capsule between the short minute count and the course-name phrase.
     *
     * Returns whether the setting was actually stored. The earlier version returned nothing and
     * gave up silently when there was no bound record, so tapping the switch did nothing at all and
     * the UI could not tell the difference between "saved" and "ignored".
     */
    suspend fun setCapsuleLongText(long: Boolean): Boolean {
        val current = stored ?: run { capsuleFailure = "no-record"; return false }
        if (!native.supported) { capsuleFailure = "unsupported"; return false }
        if (!save(current.copy(capsuleLongText = long))) {
            // Two causes look identical from the UI: the guard rejected this write because the
            // session changed underneath, or the store threw. Recording which one turns a dead
            // switch into a diagnosable one.
            capsuleFailure = if (mutableState.value.storageFailure) "store" else "stale-session"
            return false
        }
        capsuleFailure = ""
        showRecord(stored!!)
        publishNative(cached = true)
        return true
    }

    /** Why the last [setCapsuleLongText] failed, for the settings screen. Empty on success. */
    var capsuleFailure: String = ""
        private set

    suspend fun updatePeriods(periods: List<SchedulePeriod>): Boolean {
        val current = stored ?: return false
        if (!validateSchedulePeriods(periods.sortedBy { it.number })) {
            mutableState.value = mutableState.value.copy(message = AppText.Schedule.PERIODS_INVALID)
            return false
        }
        if (!save(current.copy(periods = periods.sortedBy { it.number }))) return false
        showRecord(stored!!)
        publishNative(cached = true) // Native delivery is reported separately from an atomic local save.
        return true
    }

    suspend fun unbind(): Boolean = clearBinding(logout = false)
    fun clearForLogout(): Boolean = clearBinding(logout = true)

    private fun clearBinding(logout: Boolean): Boolean {
        val owner = pendingCleanup?.owner ?: mutableState.value.owner ?: stored?.owner ?: cleanupOwner
        invalidateRequests()
        stored = null
        revision = Uuid.random().toString()
        pendingCleanup = CleanupIntent(owner, logout, revision)
        mutableState.value = ScheduleState(owner = if (logout) null else mutableState.value.owner)
        return retryPendingCleanup()
    }

    private fun retryPendingCleanup(): Boolean {
        val intent = pendingCleanup ?: return true
        val nativeOk = runCatching {
            native.clear(if (intent.logout) ScheduleNativeStatus.UNAUTHENTICATED else ScheduleNativeStatus.UNBOUND,
                if (intent.logout) null else intent.revision)
        }.isSuccess
        val storageOk = intent.owner?.let { runCatching { persistence.revoke(it) }.isSuccess } ?: true
        if (nativeOk && storageOk) {
            pendingCleanup = null
            if (intent.logout) cleanupOwner = null
        }
        mutableState.value = mutableState.value.copy(storageFailure = !storageOk || !nativeOk,
            message = if (!storageOk) AppText.Schedule.UNBIND_FAILED else if (!nativeOk) AppText.Schedule.NATIVE_UPDATE_FAILED else null)
        return nativeOk && storageOk
    }

    private suspend fun performSync(owner: String, ticket: Long, requestedId: String, resolved: (SyncResolution) -> Unit) {
        val captured = stored ?: return
        if (!isCurrent(owner, ticket, captured.account)) return
        ensureServiceOpen()
        mutableState.value = mutableState.value.copy(busy = true, message = null, serviceClosed = false)
        var loggedInThisSync = false
        val client = try { source ?: sourceFactory().also { source = it; sourceAuthenticated = false } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            if (isCurrent(owner, ticket, captured.account)) mutableState.value = mutableState.value.copy(busy = false,
                message = if (mutableState.value.snapshot == null) AppText.Schedule.NO_CACHE else AppText.Schedule.CACHE_RETAINED_HINT)
            return
        }
        suspend fun login() {
            if (!isCurrent(owner, ticket, captured.account)) throw CancellationException()
            ensureServiceOpen()
            if (loggedInThisSync) throw AcademicSessionExpiredException()
            loggedInThisSync = true
            mutableState.value = mutableState.value.copy(reauthenticating = true)
            val identity = client.authenticate(captured.account, captured.password)
            if (!isCurrent(owner, ticket, captured.account)) throw CancellationException()
            if (identity.account != captured.account) throw AcademicAuthenticationException()
            sourceAuthenticated = true
            mutableState.value = mutableState.value.copy(reauthenticating = false)
        }
        suspend fun load(): Pair<List<ScheduleTerm>, ScheduleSnapshot> {
            ensureServiceOpen()
            val terms = client.terms()
            if (!isCurrent(owner, ticket, captured.account)) throw CancellationException()
            if (terms.isEmpty() || terms.size > 128 || terms.any { it.id.isBlank() } || terms.map { it.id }.distinct().size != terms.size) throw AcademicProtocolException()
            val selected = terms.firstOrNull { it.id == requestedId }
                ?: terms.singleOrNull { it.isDefault }
                ?: terms.singleOrNull()
                ?: throw AcademicProtocolException() // Never pick the first HTML option as the current term.
            resolved(SyncResolution(selected.id, terms.singleOrNull { it.isDefault }?.id ?: terms.singleOrNull()?.id))
            ensureServiceOpen()
            return terms to client.fetch(selected)
        }
        try {
            if (!sourceAuthenticated) login()
            val (terms, response) = try { load() } catch (_: AcademicSessionExpiredException) {
                if (!isCurrent(owner, ticket, captured.account)) throw CancellationException()
                sourceAuthenticated = false
                login()
                load() // Exactly one reauthentication and one replay, never an unbounded retry.
            }
            if (!isCurrent(owner, ticket, captured.account)) return
            val latest = stored ?: return
            val expectedTerm = terms.firstOrNull { it.id == requestedId } ?: terms.singleOrNull { it.isDefault } ?: terms.singleOrNull()
            if (response.term.id != expectedTerm?.id || !validSnapshot(response)) throw AcademicProtocolException()
            if (!response.complete) {
                mutableState.value = mutableState.value.copy(message = AppText.Schedule.PARTIAL_PARSE_RETAINED)
                publishNative(cached = true)
                return
            }
            val oldHealthy = latest.snapshots.firstOrNull { it.term.id == response.term.id }
            if (response.weekMondays.isEmpty() && !oldHealthy?.weekMondays.isNullOrEmpty() && response.warnings.any { it.startsWith("CALENDAR_") }) {
                // A transient calendar failure must not erase healthy dated reminders or mark old dates fresh.
                mutableState.value = mutableState.value.copy(message = AppText.Schedule.CACHE_RETAINED_HINT)
                publishNative(cached = true)
                return
            }
            val healthy = response.copy(syncedAtMillis = nowMillis())
            val defaultId = terms.singleOrNull { it.isDefault }?.id
            val sourceTerm = if (healthy.term.id == defaultId) healthy.term.id
                else latest.sourceTermId.ifBlank { defaultId ?: healthy.term.id }
            val selectedTerm = latest.selectedTermId.takeIf { id -> terms.any { it.id == id } } ?: healthy.term.id
            val all = latest.snapshots.filterNot { it.term.id == healthy.term.id } + healthy
            // Pin BOTH the reminder source and the latest visible semester, including gated history replies.
            val pinnedIds = setOf(sourceTerm, selectedTerm)
            val pinned = all.filter { it.term.id in pinnedIds }
            val snapshots = pinned + all.filterNot { it.term.id in pinnedIds }
                .takeLast(SchedulePersistence.MAX_TERMS - pinned.size)
            val attemptKey = requestedId.ifBlank { "default" }
            val aliasAttempt = latest.dailyAttempts[attemptKey].takeIf { requestedId != healthy.term.id }
            val attempts = if (aliasAttempt == null) latest.dailyAttempts else
                latest.dailyAttempts - attemptKey + (healthy.term.id to aliasAttempt)
            val next = latest.copy(terms = terms, snapshots = snapshots, sourceTermId = sourceTerm,
                selectedTermId = selectedTerm, dailyAttempts = attempts)
            if (!save(next, owner, ticket, captured.account)) return
            showRecord(next, resetWeek = mutableState.value.snapshot == null)
            mutableState.value = mutableState.value.copy(needsCredentials = false, serviceClosed = false, message = null)
            publishNative(cached = healthy.term.id != sourceTerm)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (maintenance: AcademicMaintenanceException) {
            throw maintenance // Keep the binding/session; the coalescing layer reports this skipped attempt.
        } catch (_: AcademicAuthenticationException) {
            if (isCurrent(owner, ticket, captured.account)) {
                sourceAuthenticated = false
                mutableState.value = mutableState.value.copy(needsCredentials = true, message = AppText.Schedule.CREDENTIALS_REQUIRED)
                publishNative(cached = true)
            }
        } catch (_: AcademicSessionExpiredException) {
            if (isCurrent(owner, ticket, captured.account)) {
                sourceAuthenticated = false
                mutableState.value = mutableState.value.copy(needsCredentials = true, message = AppText.Schedule.CREDENTIALS_REQUIRED)
                publishNative(cached = true)
            }
        } catch (_: Exception) {
            if (isCurrent(owner, ticket, captured.account)) {
                mutableState.value = mutableState.value.copy(message = if (mutableState.value.snapshot == null) AppText.Schedule.NO_CACHE else AppText.Schedule.CACHE_RETAINED_HINT)
                publishNative(cached = true)
            }
        } finally {
            if (isCurrent(owner, ticket, captured.account)) mutableState.value = mutableState.value.copy(busy = false, reauthenticating = false)
        }
    }

    private fun recoverStorage(): Boolean {
        val owner = mutableState.value.owner ?: return false
        return try {
            val restored = persistence.peek()?.takeIf { persistence.restorable(it.owner) }
            if (restored?.bindingRevision != stored?.bindingRevision) {
                invalidateRequests()
                stored = restored
                revision = restored?.bindingRevision ?: Uuid.random().toString()
                native.clear(if (restored == null) ScheduleNativeStatus.UNBOUND else ScheduleNativeStatus.NOT_SYNCED, revision)
                mutableState.value = ScheduleState(owner = owner)
            }
            if (restored != null) {
                stored = restored
                showRecord(restored)
            } else {
                val prompt = !persistence.hasSeenPrompt(owner)
                if (prompt) persistence.markPromptSeen(owner)
                mutableState.value = mutableState.value.copy(showBindingPrompt = mutableState.value.showBindingPrompt || prompt)
            }
            mutableState.value = mutableState.value.copy(storageFailure = false, message = null)
            true
        } catch (_: Exception) {
            mutableState.value = mutableState.value.copy(storageFailure = true, message = AppText.Schedule.STORAGE_FAILURE)
            false
        }
    }

    private fun showRecord(record: StoredSchedule, resetWeek: Boolean = false) {
        val snapshot = record.snapshots.firstOrNull { it.term.id == record.selectedTermId }
        val sourceSnapshot = record.snapshots.firstOrNull { it.term.id == record.sourceTermId }
        val pendingCount = sourceSnapshot?.let(::scheduleUndatedCourseCount) ?: 0
        mutableState.value = mutableState.value.copy(owner = record.owner, boundAccount = record.account,
            snapshot = snapshot, sourceSnapshot = sourceSnapshot, terms = record.terms, sourceTermId = record.sourceTermId.ifBlank { null },
            selectedWeek = if (resetWeek) currentWeek(snapshot) else mutableState.value.selectedWeek,
            remindersEnabled = record.remindersEnabled, reminderLeadMinutes = record.reminderLeadMinutes,
            capsuleLongText = record.capsuleLongText,
            periods = record.periods, pendingReminderCourses = pendingCount, storageFailure = false)
    }

    private fun currentWeek(snapshot: ScheduleSnapshot?): Int {
        if (snapshot == null) return 1
        return scheduleWeekForDate(snapshot, scheduleSchoolDate(nowMillis()))
            ?: snapshot.courses.flatMap { it.weeks }.minOrNull() ?: 1
    }

    private fun save(next: StoredSchedule, owner: String = next.owner, ticket: Long = generation, account: String = next.account): Boolean {
        if (!isCurrent(owner, ticket, account)) return false
        return try {
            stored = persistence.save(next)
            true
        } catch (_: Exception) {
            mutableState.value = mutableState.value.copy(storageFailure = true, message = AppText.Schedule.STORAGE_FAILURE)
            false
        }
    }

    private fun publishNative(cached: Boolean): Boolean {
        if (!native.supported) return true
        val record = stored ?: return true
        if (!isCurrent(record.owner, generation, record.account)) return false
        val snapshot = record.snapshots.firstOrNull { it.term.id == record.sourceTermId }
        val status = when {
            mutableState.value.needsCredentials -> ScheduleNativeStatus.NEEDS_LOGIN
            snapshot == null -> ScheduleNativeStatus.NOT_SYNCED
            cached -> ScheduleNativeStatus.CACHED
            else -> ScheduleNativeStatus.READY
        }
        return runCatching { native.publish(ScheduleNativePublication(ownerRevision = revision, status = status,
            snapshot = snapshot, periods = record.periods, remindersEnabled = record.remindersEnabled,
            reminderLeadMinutes = record.reminderLeadMinutes, uncertainCount = mutableState.value.pendingReminderCourses,
            // Display-only: the island shows the instructor, but the redactor drops this before
            // anything is persisted. Sourced from the in-memory snapshot, which still has it.
            capsuleLongText = record.capsuleLongText,
            displayTeachers = snapshot?.courses.orEmpty()
                .filter { it.teacher.isNotBlank() }
                .associate { it.id to it.teacher })) }.getOrDefault(false).also {
            if (!it) nativeFailure()
        }
    }

    private fun nativeFailure() {
        mutableState.value = mutableState.value.copy(message = AppText.Schedule.NATIVE_UPDATE_FAILED)
    }

    private fun ensureServiceOpen() {
        if (SchoolServiceHours.isCacheOnly(nowMillis())) throw AcademicMaintenanceException()
    }

    private fun markServiceClosed() {
        mutableState.value = mutableState.value.copy(serviceClosed = true)
    }

    private fun clearServiceClosed() {
        if (mutableState.value.serviceClosed) mutableState.value = mutableState.value.copy(serviceClosed = false)
    }

    private fun isCurrent(owner: String, ticket: Long, account: String? = null): Boolean =
        !closed && generation == ticket && mutableState.value.owner == owner && (account == null || stored?.account == account)

    private fun invalidateRequests() {
        generation++
        retireBindingAuthority()
        cancelVerification()
        sync?.cancel()
        sync = null
        syncKey = null
        runCatching { source?.close() }
        source = null
        sourceAuthenticated = false
    }

    fun close() {
        if (closed) return
        invalidateRequests()
        closed = true
        native.close()
    }

    companion object {
        private fun validSnapshot(snapshot: ScheduleSnapshot): Boolean = snapshot.courses.size <= 1000 &&
            snapshot.courses.all { course -> course.id.isNotBlank() && course.title.isNotBlank() && course.dayOfWeek in 1..7 &&
                course.periods.isNotEmpty() && course.periods.all { it in 1..12 } && course.weeks.all { it in 0..99 } } &&
            snapshot.courses.map { it.id }.distinct().size == snapshot.courses.size &&
            snapshot.weekMondays.all { (week, date) -> week in 0..99 && runCatching { LocalDate.parse(date).dayOfWeek == DayOfWeek.MONDAY }.getOrDefault(false) }
    }
}
