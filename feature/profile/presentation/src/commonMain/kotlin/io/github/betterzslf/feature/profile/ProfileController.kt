package io.github.betterzslf.feature.profile

import io.github.betterzslf.core.text.AppText
import io.github.betterzslf.core.model.Session
import io.github.betterzslf.core.result.ApiError
import io.github.betterzslf.core.result.ApiResult
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/**
 * [MAINTENANCE] means the school window is cache-only: fields/statistics/photo metadata were not
 * read from the server this time. Anything already on screen stays, and nothing is retried.
 */
enum class ProfileReadIssue { AUTHENTICATION, MALFORMED, FAILED, MAINTENANCE }
fun profileReadMessage(issue: ProfileReadIssue): String = when (issue) {
    ProfileReadIssue.AUTHENTICATION -> AppText.Profile.SESSION_CHANGED_RELOGIN_BEFORE_PROFILE_READ
    ProfileReadIssue.MALFORMED -> AppText.Profile.INVALID_RETURNED_PROFILE_FORMAT
    ProfileReadIssue.FAILED -> AppText.Profile.PROFILE_READ_INCOMPLETE_REFRESH_TO_RETRY
    ProfileReadIssue.MAINTENANCE -> AppText.Common.SCHOOL_CACHE_ONLY
}
sealed interface ProfileAvatarState {
    data object Unrequested : ProfileAvatarState
    data object Loading : ProfileAvatarState
    data object Empty : ProfileAvatarState
    data object Missing : ProfileAvatarState
    data class Failed(val issue: AvatarIssue) : ProfileAvatarState
    data class BytesReady(val image: AvatarBytes) : ProfileAvatarState
}
data class ProfileUiState(
    val hasSession: Boolean = false, val loading: Boolean = false, val cancelled: Boolean = false,
    val fields: ProfileFields? = null, val statistics: ProfileStatistics? = null,
    val fieldsIssue: ProfileReadIssue? = null, val statisticsIssue: ProfileReadIssue? = null,
    val photoIssue: ProfileReadIssue? = null, val avatar: ProfileAvatarState = ProfileAvatarState.Unrequested,
) { override fun toString(): String = "ProfileUiState(redacted, loading=$loading)" }

/** Page/UI-dispatcher owned. All three reads and byte/decode results share one generation. */
class ProfileController(
    private val repository: ProfileSource,
    private val sessions: StateFlow<Session?>,
    private val avatars: AvatarSource,
    private val scope: CoroutineScope,
    private val sessionRevision: StateFlow<Long>? = null,
) {
    private fun currentRevision(): Long? = sessionRevision?.value
    private var owner = ProfileOwner.from(sessions.value, currentRevision())
    private val mutable = MutableStateFlow(ProfileUiState(hasSession = owner != null))
    val state: StateFlow<ProfileUiState> = mutable.asStateFlow()
    private var generation = 0L
    private var refreshJob: Job? = null
    private var closed = false
    /**
     * Values already owned when one refresh started, held only for the duration of that refresh so
     * a cache-only refusal can put them back instead of blanking a readable profile. Nothing here
     * is persisted or re-read; the bytes are zeroed whenever this set is abandoned.
     */
    private var retained: Retained? = null
    private class Retained(val fields: ProfileFields?, val statistics: ProfileStatistics?, val avatar: ProfileAvatarState)
    private val observer = scope.launch(start = CoroutineStart.UNDISPATCHED) { sessions.collect { synchronizeSession() } }
    private val revisionObserver = sessionRevision?.let { revisions ->
        scope.launch(start = CoroutineStart.UNDISPATCHED) { revisions.collect { synchronizeSession() } }
    }

    /** Retire stale fields and bytes synchronously even before either flow collector is dispatched. */
    fun visibleState(): ProfileUiState {
        if (closed) return ProfileUiState()
        synchronizeSession()
        return if (owner?.matches(sessions.value, currentRevision()) == true) mutable.value else ProfileUiState()
    }

    private fun synchronizeSession() {
        if (closed) return
        val session = sessions.value
        val revision = currentRevision()
        if (owner?.matches(session, revision) == true || owner == null && ProfileOwner.from(session, revision) == null) return
        ++generation; refreshJob?.cancel(); refreshJob = null; clearImage(); releaseRetained()
        owner = ProfileOwner.from(session, revision)
        mutable.value = ProfileUiState(hasSession = owner != null)
    }

    /** No constructor/resume requests; the page's initial read and every retry call this explicitly. */
    fun refresh() {
        if (closed) return
        synchronizeSession()
        if (mutable.value.loading) return
        val operationOwner = owner ?: return
        val bound = repository.boundToCurrentSession() ?: run {
            mutable.value = ProfileUiState(hasSession = true, fieldsIssue = ProfileReadIssue.AUTHENTICATION); return
        }
        val ticket = ++generation
        releaseRetained()
        // Snapshot what this epoch already owns, before the reset below discards it.
        val carry = Retained(mutable.value.fields, mutable.value.statistics, mutable.value.avatar)
        retained = carry
        mutable.value = ProfileUiState(hasSession = true, loading = true, avatar = ProfileAvatarState.Loading)
        refreshJob = scope.launch {
            try {
                if (!current(ticket, operationOwner, bound)) return@launch
                val fields = bound.readFields()
                if (!current(ticket, operationOwner, bound)) return@launch
                when (fields) {
                    is ApiResult.Success -> mutable.value = mutable.value.copy(fields = fields.data)
                    is ApiResult.Failure -> if (fields.error is ApiError.Maintenance) {
                        // Cache-only window: no read can succeed, so the carried values stay and the
                        // remaining endpoints are never requested.
                        mutable.value = mutable.value.restored(carry, fields = true, statistics = true, avatar = true)
                        return@launch
                    } else mutable.value = mutable.value.copy(fieldsIssue = fields.error.profileIssue())
                }
                val stats = bound.readStatistics()
                if (!current(ticket, operationOwner, bound)) return@launch
                when (stats) {
                    is ApiResult.Success -> mutable.value = mutable.value.copy(statistics = stats.data)
                    is ApiResult.Failure -> if (stats.error is ApiError.Maintenance) {
                        mutable.value = mutable.value.restored(carry, statistics = true, avatar = true)
                        return@launch
                    } else mutable.value = mutable.value.copy(statisticsIssue = stats.error.profileIssue())
                }
                val photo = bound.readPhotoMetadata()
                if (!current(ticket, operationOwner, bound)) return@launch
                when (photo) {
                    is ApiResult.Failure -> mutable.value = if (photo.error is ApiError.Maintenance) {
                        // Fields may be fresh here; the shown avatar bytes are not, so keep them and
                        // say why nothing new arrived instead of blanking a working picture.
                        mutable.value.restored(carry, avatar = true)
                    } else mutable.value.copy(photoIssue = photo.error.profileIssue(), avatar = ProfileAvatarState.Unrequested)
                    is ApiResult.Success -> when (val metadata = photo.data) {
                        ProfilePhotoMetadata.Empty -> mutable.value = mutable.value.copy(avatar = ProfileAvatarState.Empty)
                        ProfilePhotoMetadata.Missing -> mutable.value = mutable.value.copy(avatar = ProfileAvatarState.Missing)
                        ProfilePhotoMetadata.UnsupportedPath -> mutable.value = mutable.value.copy(avatar = ProfileAvatarState.Failed(AvatarIssue.UNSUPPORTED_PATH))
                        is ProfilePhotoMetadata.Resource -> {
                            if (!current(ticket, operationOwner, bound)) return@launch
                            val result = avatars.load(metadata)
                            if (!current(ticket, operationOwner, bound)) {
                                if (result is AvatarLoadResult.Image) result.image.clear()
                                return@launch
                            }
                            mutable.value = when (result) {
                                is AvatarLoadResult.Image -> mutable.value.copy(avatar = ProfileAvatarState.BytesReady(result.image))
                                // A cache-only refusal keeps the picture that already rendered and explains
                                // why no new one arrived; with nothing shown it must not claim a failure.
                                is AvatarLoadResult.Failed ->
                                    if (result.issue == AvatarIssue.MAINTENANCE) mutable.value.restored(carry, avatar = true)
                                    else mutable.value.copy(avatar = ProfileAvatarState.Failed(result.issue))
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (current(ticket, operationOwner, bound)) mutable.value = mutable.value.copy(fieldsIssue = ProfileReadIssue.FAILED, avatar = ProfileAvatarState.Failed(AvatarIssue.NETWORK))
            } finally {
                if (!closed && ticket == generation) {
                    if (!operationOwner.matches(sessions.value, currentRevision())) synchronizeSession()
                    else mutable.value = mutable.value.copy(loading = false)
                    releaseRetained()
                    refreshJob = null
                }
            }
        }
    }

    fun cancel() {
        if (closed) return
        synchronizeSession()
        if (!mutable.value.loading) return
        ++generation; refreshJob?.cancel(); refreshJob = null; clearImage(); releaseRetained()
        mutable.value = ProfileUiState(hasSession = owner?.matches(sessions.value, currentRevision()) == true, cancelled = true)
    }
    fun avatarDecodeFailed(expected: AvatarBytes) {
        if (closed || owner?.matches(sessions.value, currentRevision()) != true) return
        val ready = mutable.value.avatar as? ProfileAvatarState.BytesReady ?: return
        if (ready.image !== expected) return
        expected.clear(); mutable.value = mutable.value.copy(avatar = ProfileAvatarState.Failed(AvatarIssue.DECODE))
    }
    private fun current(ticket: Long, operationOwner: ProfileOwner, bound: BoundProfileSource): Boolean =
        !closed && ticket == generation && operationOwner.matches(sessions.value, currentRevision()) && bound.isBoundToCurrentSession
    private fun clearImage() { (mutable.value.avatar as? ProfileAvatarState.BytesReady)?.image?.clear() }

    /**
     * Reinstates the owned values a cache-only refusal would otherwise have blanked. Only the
     * requested groups are restored, so a mid-flight refusal keeps work that already succeeded.
     * Avatar bytes are restored by identity, never reloaded or re-encoded.
     */
    private fun ProfileUiState.restored(carry: Retained, fields: Boolean = false, statistics: Boolean = false, avatar: Boolean = false): ProfileUiState =
        copy(
            fields = if (fields) carry.fields ?: this.fields else this.fields,
            statistics = if (statistics) carry.statistics ?: this.statistics else this.statistics,
            fieldsIssue = if (fields) ProfileReadIssue.MAINTENANCE else this.fieldsIssue,
            statisticsIssue = if (statistics) ProfileReadIssue.MAINTENANCE else this.statisticsIssue,
            photoIssue = if (avatar) ProfileReadIssue.MAINTENANCE else this.photoIssue,
            avatar = if (avatar) carry.avatar else this.avatar,
        )

    /** Drops a retention set, zeroing bytes it still owns and no longer displays. */
    private fun releaseRetained() {
        val previous = retained ?: return
        retained = null
        val shown = (mutable.value.avatar as? ProfileAvatarState.BytesReady)?.image
        ((previous.avatar as? ProfileAvatarState.BytesReady)?.image)?.takeIf { it !== shown }?.clear()
    }

    fun close() {
        if (closed) return
        closed = true; ++generation; refreshJob?.cancel(); refreshJob = null; observer.cancel(); revisionObserver?.cancel(); clearImage(); releaseRetained()
        owner = null; mutable.value = ProfileUiState()
    }
    private fun ApiError.profileIssue(): ProfileReadIssue = when (this) {
        is ApiError.Authentication -> ProfileReadIssue.AUTHENTICATION
        is ApiError.Decode -> ProfileReadIssue.MALFORMED
        ApiError.Maintenance -> ProfileReadIssue.MAINTENANCE
        else -> ProfileReadIssue.FAILED
    }
}
