package io.github.betterzslf.schedule

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.graphics.drawable.Icon
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import io.github.betterzslf.core.text.AppText.NativeSchedule
import io.github.betterzslf.feature.schedule.ScheduleLiveBlock
import io.github.betterzslf.feature.schedule.ScheduleLivePhase
import io.github.betterzslf.feature.schedule.ScheduleLiveState
import io.github.betterzslf.feature.schedule.scheduleLiveState
import io.github.betterzslf.platform.newAndroidEncryptedStore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * The ongoing "live" timetable notification: in class, or counting down to the next class.
 *
 * This is a separate channel and a separate record from the one-shot lesson reminders, because
 * the two have different lifecycles: a reminder fires once and is dismissed, while this stays up
 * for the duration of the class and must be replaced, not re-posted. Keeping them apart also means
 * disabling this feature cannot suppress a reminder the user asked for.
 *
 * Android 16 (API 36) promotes a ProgressStyle notification with POST_PROMOTED_NOTIFICATIONS into
 * the Live Updates surface. That permission is optional to declare, and older versions ignore the
 * style, so the same content renders as an ordinary ongoing notification below API 36.
 */
/**
 * A dismissal belongs to one publication and phase, not to the user or the course's title.
 */
private fun ScheduleLiveState.dismissKey(revision: String): String = "$revision:$startsAtMillis:$phase"

private fun ScheduleLiveState.deadlineMillis(): Long =
    if (phase == ScheduleLivePhase.IN_CLASS) endsAtMillis else startsAtMillis

internal class ScheduleLiveNotifications(private val context: Context) {
    private val notifications by lazy { context.getSystemService(NotificationManager::class.java) }
    private val json = Json { ignoreUnknownKeys = true }

    private val teacherStore by lazy { newAndroidEncryptedStore(context) }
    private var teacherByBlockId: Map<String, String>? = null

    /** Derive both renderers' state from the same projection and clock, with no second timetable seed. */
    fun resolve(revision: String, blocks: List<ScheduleLiveBlock>, nowMillis: Long): ScheduleLiveState? {
        if (blocks.isEmpty()) {
            lastReason = "inactive"
            return null
        }
        val known = teacherByBlockId ?: readTeachers()
        val incoming = blocks.filter { it.teacher.isNotBlank() }.associate { it.id to it.teacher }
        // Instructor names remain encrypted and are only written when they change, not each minute.
        val merged = known + incoming
        teacherByBlockId = merged
        if (merged != known) runCatching { teacherStore.put(TEACHER_KEY, json.encodeToString(merged)) }
        val state = scheduleLiveState(blocks.map { it.copy(teacher = merged[it.id].orEmpty()) }, nowMillis)
        if (!state.active || dismissed(revision, state)) {
            lastReason = if (state.active) "dismissed" else "inactive"
            return null
        }
        return state
    }

    private fun readTeachers(): Map<String, String> = runCatching {
        val raw = teacherStore.get(TEACHER_KEY) ?: return@runCatching emptyMap()
        json.decodeFromString<Map<String, String>>(raw)
    }.getOrDefault(emptyMap())

    fun withdrawCard() {
        // A quiet timetable does not invalidate the last notification shape check.
        runCatching { notifications.cancel(TAG, NOTIFICATION_ID) }
    }

    /** Drop legacy presentation data as well as the current card when the owner changes. */
    fun clear() {
        withdrawCard()
        lastCardPromotable = false
        teacherByBlockId = emptyMap()
        runCatching { teacherStore.remove(TEACHER_KEY) }
        context.getSharedPreferences("better_zslf_schedule_live", Context.MODE_PRIVATE).edit().remove("live.v1").apply()
        context.getSharedPreferences(TAG, Context.MODE_PRIVATE).edit().remove(DISMISSED_KEY).apply()
    }

    fun post(state: ScheduleLiveState, revision: String): Boolean {
        if (state.deadlineMillis() <= System.currentTimeMillis()) {
            lastReason = "expired"
            withdrawCard()
            return false
        }
        if (!notificationsEnabled()) {
            lastReason = "disabled"
            withdrawCard()
            return false
        }
        val built = runCatching { build(state, revision) }
        lastCardPromotable = built.getOrNull()?.let(::isPromotable) ?: false
        val result = built.mapCatching { notifications.notify(TAG, NOTIFICATION_ID, it) }
        lastReason = result.exceptionOrNull()?.javaClass?.simpleName ?: ("posted:" + state.phase.name)
        return result.isSuccess
    }

    /**
     * Did this card carry the characteristics the platform needs before promoting it?
     *
     * `hasPromotableCharacteristics()` is API 36-only, and the concept does not exist below that,
     * so an older device reports false rather than claiming a capability it cannot check.
     */
    private fun isPromotable(notification: Notification): Boolean =
        Build.VERSION.SDK_INT >= 36 && runCatching { notification.hasPromotableCharacteristics() }
            .getOrDefault(false)

    /** Post an isolated synthetic notification without modifying the real card or its dismissal. */
    fun publishTest(state: ScheduleLiveState): Boolean {
        if (!notificationsEnabled()) {
            lastReason = "test: notifications disabled"
            return false
        }
        // A separate id, not the live one.
        //
        // Posting the probe under NOTIFICATION_ID meant the real reconcile -- which runs on every
        // schedule tick -- immediately overwrote it, so the probe's content was never observable.
        // Its own id also keeps a debug post from disturbing the production card.
        val result = runCatching { notifications.notify(TAG_TEST, TEST_NOTIFICATION_ID, build(state, "test", demo = true)) }
        // Record what the platform reported, including the channel's state at post time: a notify()
        // call can succeed while nothing appears (channel blocked, importance NONE), and without
        // these values a silent no-op looks identical to success.
        lastReason = result.exceptionOrNull()?.let { it::class.java.simpleName + ": " + (it.message ?: "") }
            ?: ("test-posted:" + state.phase.name +
                " channel=" + (notifications.getNotificationChannel(CHANNEL)?.importance ?: -1) +
                " enabled=" + notifications.areNotificationsEnabled())
        return result.isSuccess
    }

    /**
     * Whether the most recently built card was promotable.
     *
     * Reported to the reminder screen so "fluid cloud shows nothing" can be split into its two
     * real causes: the permission is missing, or the notification shape does not qualify.
     */
    var lastCardPromotable: Boolean = false
        private set

    /** Diagnostic for the probe: why the last live render did or did not post. */
    var lastReason: String = "never"
        private set

    private fun dismissed(revision: String, state: ScheduleLiveState): Boolean =
        context.getSharedPreferences(TAG, Context.MODE_PRIVATE).getString(DISMISSED_KEY, null) == state.dismissKey(revision)

    private fun notificationsEnabled(): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        return notifications.areNotificationsEnabled() &&
            notifications.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun build(state: ScheduleLiveState, revision: String, demo: Boolean = false): Notification {
        ensureChannel()
        val icon = context.resources.getIdentifier("schedule_ic_notification", "drawable", context.packageName)
            .takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info
        // The public (lock screen) version never names the course: it is only visible as content
        // once the user unlocks, matching the private visibility of the reminder notifications.
        val publicVersion = Notification.Builder(context, CHANNEL)
            .setSmallIcon(icon)
            .setContentTitle(NativeSchedule.LIVE_TITLE)
            .setContentText(NativeSchedule.OPEN_TIMETABLE)
            .build()
        val deadline = state.deadlineMillis()
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(icon)
            .setContentTitle(courseTitle(state))
            .setContentText(locationText(state))
            .setSubText(phaseText(state))
            .setContentIntent(openIntent(revision))
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setColor(accentColor())
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(true)
            .setWhen(deadline)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            // Drop a stale phase even if the system defers its boundary alarm.
            .setTimeoutAfter((deadline - System.currentTimeMillis()).coerceAtLeast(1_000L))
        if (!demo) builder.setDeleteIntent(dismissIntent(revision, state))
        // ShortCriticalText overrides the SystemUI countdown. Only the synthetic demo should
        // display its scripted minute stamp; a real card uses the absolute deadline in both views.
        if (demo && Build.VERSION.SDK_INT >= 36) builder.setShortCriticalText(state.chip)
        applyProgressStyle(builder, state)
        applyLegacyStyle(builder, state)
        // Promotion is an explicit request, not a side effect of using ProgressStyle: without
        // this extra the notification stays a plain ongoing one even on Android 16.
        builder.addExtras(android.os.Bundle().apply {
            putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
        })
        return builder.build()
    }

    /**
     * Bare course name for the headline.
     *
     * Falls back to the prefixed title only when the state carries no courseName, so a state built
     * by an older caller still shows something rather than an empty headline.
     */
    private fun courseTitle(state: ScheduleLiveState): String =
        state.courseName.ifBlank { state.title }

    /** Body line: the room, or nothing. The phase lives in subText and the count in the chip. */
    private fun locationText(state: ScheduleLiveState): String =
        state.location.ifBlank { NativeSchedule.OPEN_TIMETABLE }

    /** Sub-text: which phase the card is describing. */
    private fun phaseText(state: ScheduleLiveState): String =
        if (state.phase == ScheduleLivePhase.IN_CLASS) NativeSchedule.LIVE_IN_CLASS else NativeSchedule.LIVE_NEXT_CLASS

    /**
     * On API 36 the promoted Live Update treatment needs ProgressStyle. Below that the style class
     * does not exist, so the builder keeps the plain ongoing notification; the runtime check is a
     * version test, not a compile-time assumption, because minSdk is 33.
     */
    /**
     * Accent colour, following the system theme.
     *
     * Brightened in dark mode because a brand blue that reads well on white goes muddy on a dark
     * shade, and the tint is also handed to `setColor` so the whole card picks it up.
     */
    private fun accentColor(): Int = if (isNight()) 0xFF5B9DFF.toInt() else 0xFF3382FF.toInt()

    /** Track behind the progress: dimmed in dark mode so it does not outshine the progress itself. */
    private fun trackColor(): Int = if (isNight()) 0xFF2A3A55.toInt() else 0xFFD6E5FF.toInt()

    private fun isNight(): Boolean =
        (context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    private fun drawableId(name: String): Int =
        context.resources.getIdentifier(name, "drawable", context.packageName)

    /**
     * API 36 path: ProgressStyle, which is what the platform promotes.
     *
     * The three end-point icons are part of the template rather than decoration -- they are what
     * turns a bare bar into a track with a start, a current position and an end, which is how a
     * live progress card reads as a timeline instead of a percentage.
     */
    private fun applyProgressStyle(builder: Notification.Builder, state: ScheduleLiveState) {
        if (Build.VERSION.SDK_INT < 36) return
        val progress = state.progress ?: return
        runCatching {
            val done = (progress * 100f).toInt().coerceIn(0, 100)
            // Two segments that always sum to 100: no stray track at the end, no 1% sliver at the
            // start, so the bar never looks like it is pointing at nothing.
            val left = 100 - done
            val accent = accentColor()
            val track = trackColor()
            val style = Notification.ProgressStyle()
                .setStyledByProgress(true)
                .setProgress(done)
                .setProgressSegments(
                    buildList {
                        if (done > 0) add(Notification.ProgressStyle.Segment(done).setColor(accent))
                        if (left > 0) add(Notification.ProgressStyle.Segment(left).setColor(track))
                    },
                )
            // Only icon resources from this package may be used; a framework id would make
            // SystemUI look up a drawable that does not exist here and fail the whole card.
            drawableId("schedule_live_tracker").takeIf { it != 0 }
                ?.let { style.setProgressTrackerIcon(Icon.createWithResource(context, it)) }
            drawableId("schedule_live_start").takeIf { it != 0 }
                ?.let { style.setProgressStartIcon(Icon.createWithResource(context, it)) }
            drawableId("schedule_live_end").takeIf { it != 0 }
                ?.let { style.setProgressEndIcon(Icon.createWithResource(context, it)) }
            builder.setStyle(style)
        }
    }

    /**
     * Below API 36 there is no chip and no progress template, so the card keeps its four fields and
     * expands the body instead. Without this the older path showed a one-line card that lost the
     * room text entirely.
     */
    private fun applyLegacyStyle(builder: Notification.Builder, state: ScheduleLiveState) {
        if (Build.VERSION.SDK_INT >= 36) return
        runCatching { builder.setStyle(Notification.BigTextStyle().bigText(locationText(state))) }
    }

    /**
     * A dismissal is not a timeout. `setTimeoutAfter` also fires the delete intent, so without
     * telling the two apart a stage change would be recorded as "the user swiped it away" and the
     * matching class would stay silent for its whole duration.
     */
    private fun dismissIntent(revision: String, state: ScheduleLiveState): PendingIntent {
        val key = state.dismissKey(revision)
        val intent = Intent(context, ScheduleLiveDismissReceiver::class.java)
            // Extras alone are not part of PendingIntent identity; an older card must not dismiss its replacement.
            .setData(android.net.Uri.Builder().scheme(SCHEDULE_URI_SCHEME).authority(context.packageName)
                .appendPath("dismiss").appendPath(key).build())
            .putExtra(EXTRA_DISMISS_KEY, key)
            .putExtra(EXTRA_DISMISS_DEADLINE, state.deadlineMillis())
        return PendingIntent.getBroadcast(context, 3, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun ensureChannel() {
        if (notifications.getNotificationChannel(CHANNEL) != null) return
        // IMPORTANCE_DEFAULT, not LOW: a LOW channel is filed under the "Silent" section, which
        // some launchers collapse entirely, making an ongoing class notification invisible. The
        // channel still stays silent because it carries no sound and no vibration.
        val channel = NotificationChannel(CHANNEL, NativeSchedule.LIVE_CHANNEL_TITLE,
            NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = io.github.betterzslf.core.text.AppText.Schedule.LIVE_CHANNEL_DESCRIPTION
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        notifications.createNotificationChannel(channel)
    }

    private fun openIntent(revision: String): PendingIntent {
        val data = Intent().setClassName(context.packageName, "io.github.betterzslf.MainActivity")
            .setAction(context.packageName + ".schedule.OPEN")
            .setData(android.net.Uri.Builder().scheme(SCHEDULE_URI_SCHEME).authority(context.packageName)
                .appendPath(SCHEDULE_OPEN_PATH).appendPath(revision).appendPath("root").build())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, 2, data,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    internal companion object {
        /** Key in the encrypted store; deliberately not part of the redacted seed record. */
        const val TEACHER_KEY = "better-zslf.schedule.live-teachers.v1"
        /** Debug probe id and tag; deliberately distinct from the production live card. */
        const val TAG_TEST = "schedule.live.test"
        const val TEST_NOTIFICATION_ID = 0x5C5E99
        const val CHANNEL = "schedule_live_v1"
        const val TAG = "schedule.live"
        const val NOTIFICATION_ID = 1
        const val KEY = "live.v1"
        const val DISMISSED_KEY = "dismissed.v1"
        /** Broadcast extras shared with the dismiss receiver. */
        const val EXTRA_DISMISS_KEY = "better-zslf.live.dismiss_key"
        const val EXTRA_DISMISS_DEADLINE = "better-zslf.live.dismiss_deadline"
        /** Android 16 promotion request extra; the platform constant is not public API. */
        const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
    }
}

/**
 * Records that the user swiped the live card away, but only when it really was a dismissal.
 *
 * `setTimeoutAfter` delivers the same delete intent when the stage expires, so the two cases are
 * separated by comparing the deadline carried in the intent with the clock: an expiry arrives at
 * (or just after) the deadline, a dismissal arrives well before it. Mid-stage dismissals are
 * remembered per stage key, so that class does not come back until the next one starts.
 */
class ScheduleLiveDismissReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.getStringExtra(ScheduleLiveNotifications.EXTRA_DISMISS_KEY) ?: return
        val deadline = intent.getLongExtra(ScheduleLiveNotifications.EXTRA_DISMISS_DEADLINE, 0L)
        val timedOut = deadline > 0L && System.currentTimeMillis() >= deadline - TIMEOUT_SLACK_MILLIS
        if (!timedOut) ScheduleNativeWork.execute(goAsync()) {
            context.getSharedPreferences(ScheduleLiveNotifications.TAG, Context.MODE_PRIVATE)
                .edit().putString(ScheduleLiveNotifications.DISMISSED_KEY, key).apply()
            ScheduleNativeEngine.from(context).reconcile()
        }
    }

    private companion object {
        /** Anything arriving this close to the deadline is an expiry, not a user action. */
        const val TIMEOUT_SLACK_MILLIS = 1_500L
    }
}

/**
 * Debug-only: post one caller-supplied state through the standard Live Update path.
 *
 * Exists so the transition probe can be observed on devices where no vendor renderer applies --
 * an emulator, or any ROM using the native API. Top-level and public for the same reason as
 * [scheduleLiveDiagnostic]: the probe lives in a different module, and widening the engine type
 * just for a debug hook would leak into the release contract.
 */
fun scheduleLivePostTest(context: android.content.Context, state: io.github.betterzslf.feature.schedule.ScheduleLiveState): Boolean =
    ScheduleLiveNotifications(context).publishTest(state)

/**
 * Debug-only: withdraw the probe card posted by [scheduleLivePostTest].
 *
 * Needed because the probe owns its own tag and id to stay out of the production card's way, so
 * the engine's normal cancel path does not reach it. Without this, "nothing is happening now"
 * would leave the previous phase's probe card on screen.
 */
fun scheduleLiveClearTest(context: android.content.Context) {
    runCatching {
        context.getSystemService(android.app.NotificationManager::class.java)
            ?.cancel(ScheduleLiveNotifications.TAG_TEST, ScheduleLiveNotifications.TEST_NOTIFICATION_ID)
    }
}
