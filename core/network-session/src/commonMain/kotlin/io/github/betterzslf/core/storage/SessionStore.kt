package io.github.betterzslf.core.storage

import io.github.betterzslf.core.model.Session
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Internal request identity captured from one authoritative in-memory value, never two flow reads. */
internal class SessionSnapshot internal constructor(val session: Session?, private val epoch: Long) {
    val owner: String? = session?.userId
    val token: String? = session?.token
    fun matches(other: SessionSnapshot): Boolean = epoch == other.epoch && owner == other.owner && token == other.token
    fun successor(session: Session?): SessionSnapshot = SessionSnapshot(session, epoch + 1)
    fun publishRevision(target: MutableStateFlow<Long>) { target.value = epoch }
    override fun toString(): String = "SessionSnapshot(redacted)"
}

/**
 * Internal LOGIN claim identity: one client authority and one attempt token at one store-wide
 * nonce. It is not a credential record and never leaves the store's private claim slot; the
 * snapshot is the claim-time store state, advanced to the claim's own successor on acceptance.
 */
internal class LoginClaimRecord internal constructor(
    internal val nonce: Long,
    private val authority: Any,
    private val attempt: Any,
    internal var snapshot: SessionSnapshot,
) {
    internal var accepted: Boolean = false
    internal fun matches(authority: Any, attempt: Any): Boolean =
        this.authority === authority && this.attempt === attempt
    override fun toString(): String = "LoginClaimRecord(redacted)"
}

@Serializable
internal class RememberedCampusLogin(val username: String, val password: String, val owner: String) {
    override fun toString(): String = "RememberedCampusLogin(redacted)"
}

@Serializable
private class StoredCampusSession(val schema: Int, val session: Session? = null, val remembered: RememberedCampusLogin? = null) {
    override fun toString(): String = "StoredCampusSession(redacted)"
}

/**
 * One record in the platform's private encrypted store keeps the campus session and its optional
 * remembered login in sync. Old session-only records remain readable. The academic slot is separate.
 * Call mutations and request admission on the application's state dispatcher (normally UI). All
 * compare-and-clear methods below are non-suspending on that dispatcher; this is not a claim of
 * cross-thread atomicity for arbitrary platform disk IO. A failed write never publishes a new epoch.
 */
class SessionStore(
    private val store: KeyValueStore,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private var rememberedLogin: RememberedCampusLogin? = null
    private var autoAttempted: SessionSnapshot? = null
    private var autoAttemptedAt: TimeMark? = null
    private var current = SessionSnapshot(restore(), 0L)
    private val mutableRemembersLogin = MutableStateFlow(rememberedLogin != null)
    val remembersLogin: StateFlow<Boolean> = mutableRemembersLogin.asStateFlow()
    private val mutableSession = MutableStateFlow(current.session)
    val session: StateFlow<Session?> = mutableSession.asStateFlow()
    private val mutableRevision = MutableStateFlow(0L)

    /**
     * Synchronous in-memory mutation epoch, not a count of StateFlow collector notifications.
     * Even saving the same snapshot invalidates old operations; clear/save ABA must not revive them.
     * Mutations retain the state-dispatcher requirement above. The epoch is not persisted.
     */
    val revision: StateFlow<Long> = mutableRevision.asStateFlow()

    fun save(session: Session) {
        require(session.token.isNotBlank()) { "Session token must not be blank" }
        persist(session, rememberedLogin?.takeIf { it.owner == session.userId })
        publish(current.successor(session))
    }

    /** Explicit logout or password change clears the campus session AND its remembered login. */
    fun clear() {
        try {
            if (rememberedLogin != null) removeRememberedRecord() else store.remove(STORAGE_KEY)
        } finally {
            rememberedLogin = null
            publish(current.successor(null))
        }
    }

    /** Opaque internal snapshot; capture never combines an old epoch with a later flow identity. */
    internal fun captureSnapshot(): SessionSnapshot = current

    /** Same dispatcher and no suspension between identity comparison and storage invalidation. */
    internal fun clearIfCurrent(expected: SessionSnapshot): Boolean {
        if (expected.token == null || !expected.matches(current)) return false
        clear()
        return true
    }

    /** A 401 expires the token, not the user's choice to remember this account. */
    internal fun expireIfCurrent(expected: SessionSnapshot): Boolean {
        if (expected.token == null || !expected.matches(current)) return false
        try {
            if (rememberedLogin != null) persist(null, rememberedLogin) else store.remove(STORAGE_KEY)
        } finally {
            publish(current.successor(null))
        }
        return true
    }

    /** At most one automatic submission in a signed-out epoch. Never preempt a manual claim. */
    internal fun takeRememberedLogin(): RememberedCampusLogin? {
        if (current.session != null || loginClaim?.snapshot?.matches(current) == true || autoAttempted === current) return null
        val saved = rememberedLogin ?: return null
        // Protect against a newly issued token being rejected immediately by the next app read.
        if (autoAttemptedAt?.elapsedNow()?.let { it < 5.minutes } == true) return null
        autoAttempted = current
        autoAttemptedAt = TimeSource.Monotonic.markNow()
        return saved
    }

    /** A restore refused at the transport boundary was never sent; allow the next daytime resume. */
    internal fun releaseUnsentAutoLogin(snapshot: SessionSnapshot) {
        if (autoAttempted === snapshot && current === snapshot) {
            autoAttempted = null
            autoAttemptedAt = null
        }
    }

    /** A stale rejection cannot discard credentials chosen by a newer login. */
    internal fun forgetRejectedLogin(authority: Any, attempt: Any, rejected: RememberedCampusLogin) {
        val snapshot = loginClaimSnapshot(authority, attempt) ?: return
        if (!snapshot.matches(current) || rememberedLogin !== rejected) return
        forgetRememberedLogin()
    }

    /** Retain a valid campus session but stop automatic login and remove its saved password. */
    fun forgetRememberedLogin() {
        loginClaim = null
        try {
            val session = current.session
            if (session == null) removeRememberedRecord() else persist(session, null)
        } finally {
            rememberedLogin = null
            mutableRemembersLogin.value = false
        }
    }

    // ---- Store-wide LOGIN claim registry -----------------------------------------------
    // One latest claim nonce retires every earlier claim and accepted continuation across EVERY
    // client over this store; a claim is only ever the explicit SUBMIT below. Like the mutations
    // above, every registry operation is a synchronous state-dispatcher operation.

    private var loginClaim: LoginClaimRecord? = null
    private var loginClaimNonce: Long = 0L

    /** Store-wide claim generation; advances on every explicit SUBMIT, never on capture. */
    internal fun loginClaimGeneration(): Long = loginClaimNonce

    /**
     * Explicit SUBMIT only: installs this attempt as the latest store-wide claim (nonce + 1) over
     * the store snapshot current right now, retiring any earlier claim and any accepted
     * continuation, including another client's over this store. Capture itself never reaches here.
     */
    internal fun claimLogin(authority: Any, attempt: Any) {
        loginClaimNonce += 1
        loginClaim = LoginClaimRecord(loginClaimNonce, authority, attempt, captureSnapshot())
    }

    /** Passive currency check for one client's attempt. */
    internal fun isLoginClaimCurrent(authority: Any, attempt: Any): Boolean {
        val claim = loginClaim ?: return false
        return claim.matches(authority, attempt)
    }

    /**
     * Owner-first cancel: only the attempt that still owns the current claim (claimed or
     * accepted) clears it; anything else is a false with no mutation of the claim, the session,
     * the epoch or the backing storage.
     */
    internal fun cancelLoginClaim(authority: Any, attempt: Any): Boolean {
        if (!isLoginClaimCurrent(authority, attempt)) return false
        loginClaim = null
        return true
    }

    /** The claim-time snapshot for dispatch admission; only a claimed, not-yet-accepted attempt. */
    internal fun loginClaimSnapshot(authority: Any, attempt: Any): SessionSnapshot? =
        loginClaim?.takeIf { it.matches(authority, attempt) && !it.accepted }?.snapshot

    /**
     * Synchronous compare-and-save: proceeds only while this attempt still owns the current claim
     * and the store still holds the claim-time snapshot — an external save or clear in between
     * retires it even when the written value would be identical, because the epoch advanced. A
     * successful save commits its own successor and arms the accepted continuation; a failed
     * storage write propagates without publishing anything.
     */
    internal fun saveLoginIfCurrent(
        authority: Any, attempt: Any, expected: SessionSnapshot, session: Session, remembered: RememberedCampusLogin? = null,
    ): Boolean {
        require(session.token.isNotBlank()) { "Session token must not be blank" }
        val claim = loginClaim ?: return false
        if (!claim.matches(authority, attempt) || claim.accepted || !expected.matches(current)) return false
        persist(session, remembered)
        val successor = expected.successor(session)
        claim.snapshot = successor
        claim.accepted = true
        publish(successor)
        return true
    }

    /** Exactly-once consumption of the owning accepted continuation; consumption ends the claim. */
    internal fun consumeLoginContinuation(authority: Any, attempt: Any): Boolean {
        val claim = loginClaim ?: return false
        if (!claim.matches(authority, attempt) || !claim.accepted || !claim.snapshot.matches(current)) return false
        loginClaim = null
        return true
    }

    private fun publish(next: SessionSnapshot) {
        // Invalidate every old binding BEFORE either observer flow resumes. The two public flows
        // remain compatibility views; request authority comes only from this single record.
        current = next
        mutableRemembersLogin.value = rememberedLogin != null
        next.publishRevision(mutableRevision)
        mutableSession.value = next.session
    }

    private fun persist(session: Session?, remembered: RememberedCampusLogin?) {
        // Keep writing the legacy format for session-only logins. A remembered pair and its token
        // always change together; logging in without remembering can never leave an old pair behind.
        val encoded = if (remembered == null && session != null) json.encodeToString(Session.serializer(), session)
            else json.encodeToString(StoredCampusSession.serializer(), StoredCampusSession(SCHEMA, session, remembered))
        store.put(STORAGE_KEY, encoded)
        rememberedLogin = remembered
    }

    private fun removeRememberedRecord() {
        try {
            store.remove(STORAGE_KEY)
        } catch (_: Exception) {
            // Some stores can replace a record even when deletion fails. A tombstone has no secrets.
            persist(null, null)
        }
    }

    private fun restore(): Session? {
        val encoded = store.get(STORAGE_KEY) ?: return null
        val restored = try {
            val element = json.parseToJsonElement(encoded) as? JsonObject ?: throw SerializationException("Expected a session object")
            if ("schema" in element && "token" !in element) {
                json.decodeFromString(StoredCampusSession.serializer(), encoded).takeIf { it.schema == SCHEMA }
            } else {
                StoredCampusSession(SCHEMA, json.decodeFromString(Session.serializer(), encoded))
            }
        } catch (_: IllegalArgumentException) {
            null
        }
        val session = restored?.session?.takeIf { it.token.isNotBlank() }
        rememberedLogin = restored?.remembered?.takeIf {
            it.username.isNotBlank() && it.password.isNotBlank() && it.owner.isNotBlank() &&
                (session == null || session.userId == it.owner)
        }
        if (session == null && rememberedLogin == null) store.remove(STORAGE_KEY)
        return session
    }

    companion object {
        const val STORAGE_KEY: String = "better-zslf.session.v1"
        private const val SCHEMA = 2
    }
}
