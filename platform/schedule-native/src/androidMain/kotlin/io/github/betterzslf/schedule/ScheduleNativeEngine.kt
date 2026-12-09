package io.github.betterzslf.schedule

import android.Manifest
import android.app.ActivityManager
import android.app.AlarmManager
import android.appwidget.AppWidgetManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import io.github.betterzslf.core.text.AppText
import io.github.betterzslf.core.text.AppText.NativeSchedule
import io.github.betterzslf.feature.schedule.ScheduleLiveBlock
import io.github.betterzslf.feature.schedule.scheduleNextBoundaryMillis
import io.github.betterzslf.feature.schedule.scheduleOccurrences
import io.github.betterzslf.feature.schedule.scheduleTodayOccurrences
import io.github.betterzslf.platform.ScheduleNativeCapabilities
import io.github.betterzslf.platform.ScheduleNativeFlymeTarget
import io.github.betterzslf.platform.ScheduleNativeOccurrence
import io.github.betterzslf.platform.ScheduleNativeOpenRequest
import io.github.betterzslf.platform.ScheduleNativeProgressDelivery
import io.github.betterzslf.platform.ScheduleNativePublication
import io.github.betterzslf.platform.ScheduleNativeReminderPlan
import io.github.betterzslf.platform.ScheduleNativeStatus
import io.github.betterzslf.platform.ScheduleVendor
import io.github.betterzslf.platform.scheduleNativeCanPublish
import io.github.betterzslf.platform.scheduleNativeCoveredReminder
import io.github.betterzslf.platform.scheduleNativeDeliveryDue
import io.github.betterzslf.platform.scheduleNativeDueArmedIds
import io.github.betterzslf.platform.scheduleNativeFlymeTarget
import io.github.betterzslf.platform.scheduleNativeFutureReminders
import io.github.betterzslf.platform.scheduleNativeLiveRefresh
import io.github.betterzslf.platform.scheduleNativeNextMinute
import io.github.betterzslf.platform.scheduleNativeProgressDelivery
import io.github.betterzslf.platform.scheduleNativeRedrawPlan
import io.github.betterzslf.platform.scheduleNativeRedact
import io.github.betterzslf.platform.scheduleNativeRevisionValid
import io.github.betterzslf.schedule.vendor.FlymeLiveRenderer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

private const val DAY = 86_400_000L
private const val FUTURE_DAYS = 14L
private const val SCHEDULE_LIVE_PROGRESS_PATH = "live-progress"
private const val MAX_ALARMS = 128
private const val CHANNEL = "schedule_lessons_v1"
private const val TAG_PREFIX = "schedule.lesson:"
internal const val SCHEDULE_URI_SCHEME = "better-zslf-schedule"
internal const val SCHEDULE_OPEN_PATH = "open"
internal const val SCHEDULE_ALARM_PATH = "remind"
internal const val SCHEDULE_RECONCILE_PATH = "reconcile"
internal const val SCHEDULE_STOP_FLYME_PATH = "stop-flyme"

@Serializable
internal data class ScheduleAlarmRecord(val id: String, val triggerAtMillis: Long, val exact: Boolean)

@Serializable
private data class ScheduleNativeStoredState(
    val ownerRevision: String? = null,
    val status: ScheduleNativeStatus = ScheduleNativeStatus.UNAUTHENTICATED,
    val publication: ScheduleNativePublication? = null,
    val alarms: List<ScheduleAlarmRecord> = emptyList(),
    val deliveredIds: List<String> = emptyList(),
)

internal data class ScheduleNativeView(
    val ownerRevision: String?,
    val status: ScheduleNativeStatus,
    val publication: ScheduleNativePublication?,
    val occurrences: List<ScheduleNativeOccurrence>,
    val nowMillis: Long,
    val stale: Boolean,
    val uncertainCount: Int,
)

/** Private per-applicationId state, no HTTP or credential access. All owner-sensitive actions share a lock. */
internal class ScheduleNativeEngine private constructor(private val context: Context) {
    companion object {
        /** Statuses whose cached timetable is trustworthy enough to describe as "now". */
        private val LIVE_STATUSES = setOf(ScheduleNativeStatus.READY, ScheduleNativeStatus.CACHED)
        @Volatile private var instance: ScheduleNativeEngine? = null
        fun from(context: Context): ScheduleNativeEngine = instance ?: synchronized(this) {
            instance ?: ScheduleNativeEngine(context.applicationContext).also { instance = it }
        }
    }
    private val preferences = context.getSharedPreferences("schedule_native_v1", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val alarms = requireNotNull(context.getSystemService(AlarmManager::class.java))
    private val notifications = requireNotNull(context.getSystemService(NotificationManager::class.java))
    private val liveNotifications = ScheduleLiveNotifications(context)
    private val vendorLive = io.github.betterzslf.schedule.vendor.VendorLiveDispatcher()
    /** Debug-only trace of the last live-notification decision. */
    private val liveDebug = kotlinx.coroutines.flow.MutableStateFlow("none")
    private var state = load()
    private var needsRearm = true
    private val mutableCapabilities = MutableStateFlow(ScheduleNativeCapabilities(supported = true))
    val capabilities = mutableCapabilities.asStateFlow()
    private val mutableOpenRequests = MutableStateFlow<ScheduleNativeOpenRequest?>(null)
    val openRequests = mutableOpenRequests.asStateFlow()

    private fun load(): ScheduleNativeStoredState = runCatching {
        val raw = preferences.getString("state", null) ?: return@runCatching ScheduleNativeStoredState()
        if (raw.length > 2_000_000) return@runCatching ScheduleNativeStoredState()
        val saved = json.decodeFromString<ScheduleNativeStoredState>(raw)
        if (saved.ownerRevision?.let(::validRevision) == false || saved.alarms.size > MAX_ALARMS ||
            saved.publication?.ownerRevision?.let { it != saved.ownerRevision } == true) ScheduleNativeStoredState() else saved
    }.getOrDefault(ScheduleNativeStoredState())

    private fun save(next: ScheduleNativeStoredState): Boolean = runCatching {
        if (!preferences.edit().putString("state", json.encodeToString(next)).commit()) return@runCatching false
        state = next
        true
    }.getOrDefault(false)

    @Synchronized fun refreshCapabilities() { mutableCapabilities.value = readCapabilities() }

    private fun ensureChannel() {
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, NativeSchedule.REMINDER_TITLE, NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = NativeSchedule.REMINDER_CHANNEL_DESCRIPTION
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        })
    }
    private fun appNotificationsAllowed(): Boolean =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            notifications.areNotificationsEnabled()

    private fun readCapabilities(): ScheduleNativeCapabilities {
        ensureChannel()
        val power = requireNotNull(context.getSystemService(PowerManager::class.java))
        val activity = requireNotNull(context.getSystemService(ActivityManager::class.java))
        return ScheduleNativeCapabilities(
            supported = true,
            notificationsGranted = appNotificationsAllowed() &&
                notifications.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE,
            exactAlarmsAllowed = alarms.canScheduleExactAlarms(),
            batteryRestricted = activity.isBackgroundRestricted || power.isPowerSaveMode || !power.isIgnoringBatteryOptimizations(context.packageName),
            pinWidgetsSupported = AppWidgetManager.getInstance(context).isRequestPinAppWidgetSupported,
            vendor = detectVendor(),
            // Both are API 36 surface; below that the concepts do not exist, so false rather than a
            // misleading "not allowed".
            promotedAllowed = if (Build.VERSION.SDK_INT >= 36) {
                runCatching { notifications.canPostPromotedNotifications() }.getOrDefault(false)
            } else false,
            lastCardPromotable = liveNotifications.lastCardPromotable,
            flymeBackgroundAvailable = flymeTarget != null && appNotificationsAllowed(),
            flymeBackgroundRunning = flymeRun != null,
        )
    }

    /**
     * Manufacture strings are the only public signal for these battery managers. Matched on the
     * whole lowercase token set because a device can report e.g. "Xiaomi" under brand and a
     * chipset codename under manufacturer.
     */
    private fun detectVendor(): ScheduleVendor {
        // Exercise the production dispatch path in the isolated debug probe, not in installed editions.
        if (FlymeLiveRenderer.FORCE_VENDOR_FOR_TESTING && context.packageName.endsWith(".scheduleprobe") &&
            context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) return ScheduleVendor.MEIZU
        val brand = (Build.BRAND + " " + Build.MANUFACTURER).lowercase()
        return when {
            brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco") -> ScheduleVendor.XIAOMI
            brand.contains("huawei") || brand.contains("honor") -> ScheduleVendor.HUAWEI
            brand.contains("oppo") || brand.contains("realme") || brand.contains("oneplus") -> ScheduleVendor.OPPO
            brand.contains("vivo") || brand.contains("iqoo") -> ScheduleVendor.VIVO
            brand.contains("meizu") || brand.contains("mblu") -> ScheduleVendor.MEIZU
            brand.contains("samsung") -> ScheduleVendor.SAMSUNG
            else -> ScheduleVendor.AOSP
        }
    }

    @Synchronized fun publish(publication: ScheduleNativePublication): Boolean {
        if (!scheduleNativeCanPublish(state.ownerRevision, publication)) return false
        val safe = scheduleNativeRedact(publication)
        // The teacher names are display-only and must not reach storage, so they live on a field the
        // persisted copy keeps blank. Reading them back from `safe` meant they were always empty and
        // the teacher column rendered blank on every device with nothing failing to explain why.
        //
        // The previous attempt kept them by saving `safe.copy(displayTeachers = ...)`, which quietly
        // put the names in the JSON on disk -- the opposite of the intent. They are held in memory
        // here instead, and save() writes the redacted publication.
        if (!save(state.copy(status = safe.status, publication = safe))) return false
        displayNames = publication.displayTeachers
        return reconcile()
    }

    /** In-memory gate is invalidated before any fallible I/O; old pending intents can never post in this process. */
    @Synchronized fun clear(status: ScheduleNativeStatus, ownerRevision: String?) {
        require(status in setOf(ScheduleNativeStatus.UNAUTHENTICATED, ScheduleNativeStatus.UNBOUND, ScheduleNativeStatus.NOT_SYNCED))
        require(ownerRevision == null || validRevision(ownerRevision))
        require(status != ScheduleNativeStatus.UNAUTHENTICATED || ownerRevision == null)
        val previous = state
        val next = ScheduleNativeStoredState(ownerRevision = ownerRevision, status = status)
        state = next
        updateFlymeTarget(null, System.currentTimeMillis())
        if (ownerRevision == null || mutableOpenRequests.value?.ownerRevision != ownerRevision) mutableOpenRequests.value = null
        previous.alarms.forEach { cancelAlarm(it.id, previous.ownerRevision) }
        cancelRedraw(SCHEDULE_RECONCILE_PATH)
        cancelRedraw(SCHEDULE_LIVE_PROGRESS_PATH)
        setScreenOnRefresh(false)
        cancelLessonNotifications()
        displayNames = emptyMap()
        liveNotifications.clear()
        vendorLive.cancel(context)
        val persisted = save(next)
        val widgetsCleared = ScheduleWidgets.update(context, view(System.currentTimeMillis()))
        if (!persisted || !widgetsCleared) throw IllegalStateException("Native schedule invalidation could not be completed")
        reconcile()
    }

    @Synchronized fun reconcile(force: Boolean = false): Boolean = reconcile(force, null)

    private fun reconcile(force: Boolean, deliver: ScheduleAlarmRecord?): Boolean {
        val rearm = needsRearm || force
        val now = System.currentTimeMillis()
        val projection = view(now)
        val capability = readCapabilities()
        mutableCapabilities.value = capability
        val publication = projection.publication
        val canRemind = publication != null && publication.remindersEnabled && capability.notificationsGranted &&
            projection.status in setOf(ScheduleNativeStatus.READY, ScheduleNativeStatus.CACHED, ScheduleNativeStatus.NEEDS_LOGIN)
        val future = if (canRemind) scheduleNativeFutureReminders(projection.occurrences, now,
            publication!!.reminderLeadMinutes, state.deliveredIds.toSet()).map {
            ScheduleAlarmRecord(it.id, it.triggerAtMillis, capability.exactAlarmsAllowed)
        } else emptyList()
        // A boundary broadcast can acquire the lock before an already-armed reminder broadcast.
        // Keep that same-process due record until its bounded delivery deadline, without arming a
        // past alarm, even on a normal cold process receiving that broadcast. Explicit boot/clock
        // rebuilds drop due records; only future alarms get rearmed after process creation.
        val dueIds = if (canRemind) scheduleNativeDueArmedIds(
            state.alarms.map { ScheduleNativeReminderPlan(it.id, it.triggerAtMillis) }, projection.occurrences,
            now, publication!!.reminderLeadMinutes, state.deliveredIds.toSet(), force,
        ) else emptySet()
        val due = state.alarms.filter { it.id in dueIds }
        val desired = (due + future).distinctBy { it.id }.take(MAX_ALARMS)
        val old = state.alarms.associateBy { it.id }
        val desiredIds = desired.map { it.id }.toSet()
        old.values.filter { it.id !in desiredIds || desired.firstOrNull { next -> next.id == it.id } != it }
            .forEach { cancelAlarm(it.id, state.ownerRevision) }
        var success = true
        val scheduled = desired.mapNotNull { record ->
            if (record.id in dueIds || (!rearm && old[record.id] == record)) record
            else runCatching { schedule(record, state.ownerRevision!!) }.getOrElse { success = false; null }
        }
        val aliveIds = projection.occurrences.map { it.id }.toSet()
        val updated = state.copy(alarms = scheduled, deliveredIds = state.deliveredIds.filter { it in aliveIds }.takeLast(256))
        if (updated != state && !save(updated)) success = false
        // Muting the one-shot reminder channel must not suppress the separate live card.
        val livePublication = publication?.takeIf { projection.status in LIVE_STATUSES && appNotificationsAllowed() }
        // Reminder bookkeeping can cross a bell. Resolve and schedule the live card from
        // the latest wall clock, not the time captured before all that work.
        val liveNow = System.currentTimeMillis()
        var livePosted = false
        var coveredReminder: String? = null
        var flymeTargetForPost: ScheduleNativeFlymeTarget? = null
        lastColumnsTrace = "no active card"
        if (livePublication != null) {
            val liveBlocks = liveBlocksFor(projection, liveNow)
            val liveState = liveNotifications.resolve(livePublication.ownerRevision, liveBlocks, liveNow)
            if (liveState != null) {
                lastColumnsTrace = "phase=${liveState.phase}; teacherPresent=${liveState.teacher.isNotBlank()}; periods=${liveState.periodText}"
            }
            val vendorClaimed = liveState != null && vendorLive.publish(
                context, liveState, capability.vendor, capsuleLongText = livePublication.capsuleLongText, nowMillis = liveNow)
            if (vendorClaimed && capability.vendor == ScheduleVendor.MEIZU && liveState != null) {
                flymeTargetForPost = scheduleNativeFlymeTarget(livePublication.ownerRevision, projection.occurrences, liveState)
                flymePostedMinute = liveNow / 60_000L
            }
            if (!vendorClaimed) vendorLive.cancel(context)
            livePosted = if (liveState == null || vendorClaimed) {
                liveNotifications.withdrawCard()
                vendorClaimed
            } else liveNotifications.post(liveState, livePublication.ownerRevision)
            val reason = if (vendorClaimed) "vendor=${capability.vendor}" else liveNotifications.lastReason
            liveDebug.value = "status=${projection.status} blocks=${liveBlocks.size} reason=$reason"
            // Restore the pre-class overlap guard without the old whole-day reminder sweep.
            coveredReminder = scheduleNativeCoveredReminder(liveState, livePosted)
        } else {
            liveDebug.value = "skip status=${projection.status}"
            liveNotifications.withdrawCard()
            vendorLive.cancel(context)
        }
        if (canRemind && publication != null) {
            refreshVisibleNotifications(projection, coveredReminder)
            // Decide coverage before notifying, not after an alert has already gone out. A muted or
            // failed live renderer must not swallow a due reminder; another lesson keeps its alert.
            if (deliver != null && deliver.id != coveredReminder) {
                val occurrence = projection.occurrences.firstOrNull { it.id == deliver.id }
                if (occurrence != null && scheduleNativeDeliveryDue(occurrence, deliver.triggerAtMillis,
                        publication.reminderLeadMinutes, System.currentTimeMillis())) {
                    postNotification(occurrence, publication.ownerRevision)
                }
            }
        } else cancelLessonNotifications()
        updateFlymeTarget(flymeTargetForPost, liveNow)
        setScreenOnRefresh(flymeTargetForPost != null)
        val liveRefresh = if (livePublication != null) scheduleNativeLiveRefresh(projection.occurrences, liveNow) else null
        val widgetOrReminderBoundary = if (ScheduleWidgets.hasWidgets(context) || canRemind) {
            scheduleNextBoundaryMillis(projection.occurrences, now)
        } else null
        val redraw = scheduleNativeRedrawPlan(liveRefresh, widgetOrReminderBoundary, livePosted)
        // Keep a separate deadline alarm even when a minute redraw is delayed. Android still
        // shares an idle quota across this app's alarms; this is not a minute-by-minute guarantee.
        if (!scheduleRedraw(SCHEDULE_RECONCILE_PATH, redraw.boundaryAtMillis, capability.exactAlarmsAllowed,
                RedrawDelivery.BOUNDARY, rearm)) success = false
        val delivery = when (scheduleNativeProgressDelivery(
            capability.vendor, flymeTargetForPost != null, capability.exactAlarmsAllowed, flymeRun != null,
        )) {
            ScheduleNativeProgressDelivery.PASSIVE -> RedrawDelivery.PASSIVE_PROGRESS
            ScheduleNativeProgressDelivery.FLYME_WAKE -> RedrawDelivery.FLYME_PROGRESS
            ScheduleNativeProgressDelivery.FLYME_IDLE -> RedrawDelivery.FLYME_EXACT_IDLE_PROGRESS
        }
        if (!scheduleRedraw(SCHEDULE_LIVE_PROGRESS_PATH, redraw.progressAtMillis,
                capability.exactAlarmsAllowed, delivery, rearm)) success = false
        if (!ScheduleWidgets.update(context, projection)) success = false
        needsRearm = !success
        return success
    }

    private class FlymeRun(val token: String, val target: ScheduleNativeFlymeTarget, val expiresElapsed: Long) {
        val ended = CompletableDeferred<Unit>()
    }
    private var flymeTarget: ScheduleNativeFlymeTarget? = null
    private var flymeRun: FlymeRun? = null
    private var flymePostedMinute = Long.MIN_VALUE

    @Synchronized fun setFlymeBackgroundLive(enabled: Boolean): Boolean {
        if (!enabled) {
            finishFlymeBackground(flymeRun?.token ?: return true)
            return true
        }
        if (flymeRun != null) return true
        val now = System.currentTimeMillis()
        val target = flymeTarget?.takeIf { it.endsAtMillis > now && it.ownerRevision == state.ownerRevision } ?: return false
        return runCatching {
            if (!appNotificationsAllowed() || !ScheduleFlymeRefreshService.ensureStatusChannel(context)) return false
            val token = UUID.randomUUID().toString()
            flymeRun = FlymeRun(token, target, SystemClock.elapsedRealtime() + target.endsAtMillis - now)
            checkNotNull(context.startForegroundService(ScheduleFlymeRefreshService.intent(context).putExtra(
                ScheduleFlymeRefreshService.EXTRA_TOKEN, token)))
            reportFlymeBackground()
            true
        }.getOrElse {
            stopFlymeRun()
            false
        }
    }

    @Synchronized fun flymeBackgroundEndSignal(token: String): Deferred<Unit>? =
        flymeRun?.takeIf { it.token == token }?.ended

    /** A non-sticky service may refresh only the class explicitly chosen by the current owner. */
    @Synchronized fun flymeBackgroundDelay(token: String): Long? {
        val run = flymeRun?.takeIf { it.token == token } ?: return null
        if (state.ownerRevision != run.target.ownerRevision || state.status !in LIVE_STATUSES ||
            !appNotificationsAllowed() || !ScheduleFlymeRefreshService.statusChannelAllowed(context)) return null
        val now = System.currentTimeMillis()
        if (now >= run.target.endsAtMillis || flymePostedMinute != now / 60_000L) reconcile()
        if (flymeRun !== run) return null
        val wall = System.currentTimeMillis()
        val remaining = minOf(run.target.endsAtMillis - wall, run.expiresElapsed - SystemClock.elapsedRealtime())
        if (remaining <= 0L) return null
        return minOf(remaining, (scheduleNativeNextMinute(wall) - wall + 350L))
    }

    @Synchronized fun finishFlymeBackground(token: String) {
        if (flymeRun?.token != token) return
        stopFlymeRun()
        // Resume the ordinary countdown's idle-capable alarm when the optional service stops.
        ScheduleNativeWork.execute { reconcile() }
    }

    private fun stopFlymeRun() {
        val run = flymeRun ?: return
        flymeRun = null
        // Signal rather than stopping a startForegroundService call that is still being delivered.
        run.ended.complete(Unit)
        reportFlymeBackground()
    }

    private fun updateFlymeTarget(target: ScheduleNativeFlymeTarget?, nowMillis: Long) {
        flymeTarget = target
        if (flymeRun?.target?.isCurrent(target, nowMillis) == false) stopFlymeRun()
        reportFlymeBackground()
    }

    private fun reportFlymeBackground() {
        mutableCapabilities.value = mutableCapabilities.value.copy(
            flymeBackgroundAvailable = flymeTarget != null,
            flymeBackgroundRunning = flymeRun != null,
        )
    }

    private var screenOnReceiver: BroadcastReceiver? = null

    /** Recompute both minute surfaces on screen-on if the OS deferred a refresh. */
    private fun setScreenOnRefresh(enabled: Boolean) {
        val registered = screenOnReceiver
        if (!enabled && registered != null) {
            runCatching { context.unregisterReceiver(registered) }
            screenOnReceiver = null
        } else if (enabled && registered == null) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == Intent.ACTION_SCREEN_ON || intent.action == Intent.ACTION_USER_PRESENT) {
                        ScheduleNativeWork.execute(goAsync()) { reconcile() }
                    }
                }
            }
            runCatching {
                val events = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_USER_PRESENT) }
                context.registerReceiver(receiver, events, Context.RECEIVER_NOT_EXPORTED)
                screenOnReceiver = receiver
            }
        }
    }

    private fun schedule(record: ScheduleAlarmRecord, revision: String): ScheduleAlarmRecord {
        val operation = reminderIntent(record.id, revision)
        if (record.exact) {
            try { alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, record.triggerAtMillis, operation); return record }
            catch (_: SecurityException) { /* Permission may have been revoked between capability read and dispatch. */ }
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, record.triggerAtMillis, operation)
        return record.copy(exact = false)
    }

    @Synchronized fun onAlarm(intent: Intent) {
        val uri = intent.data ?: return
        if (uri.scheme != SCHEDULE_URI_SCHEME || uri.authority != context.packageName) return
        val parts = uri.pathSegments
        if (parts.size == 2 && parts[0] == SCHEDULE_STOP_FLYME_PATH) {
            finishFlymeBackground(parts[1])
            return
        }
        val path = parts.singleOrNull()
        if (path == SCHEDULE_RECONCILE_PATH || path == SCHEDULE_LIVE_PROGRESS_PATH) {
            // These PendingIntents are one-shot. A queued broadcast can outlive a wall-clock
            // adjustment; don't let its consumed entry suppress rearming at the same target.
            redrawAlarms.remove(path)
            reconcile()
            return
        }
        if (parts.size != 3 || parts[0] != SCHEDULE_ALARM_PATH || parts[1] != state.ownerRevision) return
        val id = parts[2]
        val record = state.alarms.firstOrNull { it.id == id } ?: return
        val projection = view(System.currentTimeMillis())
        val publication = projection.publication ?: return
        val occurrence = projection.occurrences.firstOrNull { it.id == id } ?: return
        val capability = readCapabilities()
        mutableCapabilities.value = capability
        if (!publication.remindersEnabled || !capability.notificationsGranted || id in state.deliveredIds ||
            projection.status !in setOf(ScheduleNativeStatus.READY, ScheduleNativeStatus.CACHED, ScheduleNativeStatus.NEEDS_LOGIN) ||
            !scheduleNativeDeliveryDue(occurrence, record.triggerAtMillis, publication.reminderLeadMinutes, projection.nowMillis)) { reconcile(); return }
        // Persist delivery before posting. A replay never emits another alert for this continuous block.
        if (!save(state.copy(deliveredIds = (state.deliveredIds + id).distinct().takeLast(256)))) return
        reconcile(force = false, deliver = record)
    }

    private fun view(now: Long): ScheduleNativeView {
        val publication = state.publication?.takeIf { it.ownerRevision == state.ownerRevision }
        val source = publication?.snapshot
        val occurrences = if (source == null || !source.complete) emptyList() else
            scheduleOccurrences(source, publication!!.periods, now - DAY, now + FUTURE_DAYS * DAY).map {
                ScheduleNativeOccurrence(it.id, it.title, it.location, it.date, it.startsAtMillis, it.endsAtMillis,
                    periods = it.periods, courseId = it.course.id)
            }
        return ScheduleNativeView(state.ownerRevision, state.status, publication, occurrences, now,
            state.status in setOf(ScheduleNativeStatus.CACHED, ScheduleNativeStatus.NEEDS_LOGIN) ||
                source?.syncedAtMillis?.let { it > 0 && now - it > DAY } == true,
            publication?.uncertainCount ?: 0)
    }

    private fun validRevision(value: String): Boolean = scheduleNativeRevisionValid(value)

    private fun reminderIntent(id: String, revision: String): PendingIntent = PendingIntent.getBroadcast(context, 0,
        Intent(context, ScheduleAlarmReceiver::class.java).setData(uri(SCHEDULE_ALARM_PATH, revision, id)),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    private fun cancelAlarm(id: String, revision: String?) {
        if (revision == null) return
        val operation = PendingIntent.getBroadcast(context, 0,
            Intent(context, ScheduleAlarmReceiver::class.java).setData(uri(SCHEDULE_ALARM_PATH, revision, id)),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE) ?: return
        alarms.cancel(operation); operation.cancel()
    }
    private enum class RedrawDelivery(val type: Int, val exactWhileIdle: Boolean) {
        BOUNDARY(AlarmManager.RTC_WAKEUP, true),
        FLYME_EXACT_IDLE_PROGRESS(AlarmManager.RTC_WAKEUP, true),
        FLYME_PROGRESS(AlarmManager.RTC_WAKEUP, false),
        PASSIVE_PROGRESS(AlarmManager.RTC, false),
    }

    private data class RedrawAlarm(val timeMillis: Long, val exact: Boolean, val delivery: RedrawDelivery)
    private val redrawAlarms = mutableMapOf<String, RedrawAlarm>()

    private fun redrawIntent(path: String, flag: Int): PendingIntent? = PendingIntent.getBroadcast(context, 0,
        Intent(context, ScheduleAlarmReceiver::class.java).setData(uri(path)), flag or PendingIntent.FLAG_IMMUTABLE)

    private fun cancelRedraw(path: String) {
        redrawAlarms.remove(path)
        redrawIntent(path, PendingIntent.FLAG_NO_CREATE)?.let { alarms.cancel(it) }
    }

    private fun scheduleRedraw(path: String, timeMillis: Long?, exact: Boolean, delivery: RedrawDelivery, rearm: Boolean): Boolean {
        if (timeMillis == null) { cancelRedraw(path); return true }
        if (!rearm && redrawAlarms[path] == RedrawAlarm(timeMillis, exact, delivery)) return true
        return runCatching {
            val operation = requireNotNull(redrawIntent(path, PendingIntent.FLAG_UPDATE_CURRENT))
            val type = delivery.type
            var scheduledExactly = exact
            if (exact) {
                try {
                    if (delivery.exactWhileIdle) alarms.setExactAndAllowWhileIdle(type, timeMillis, operation)
                    else alarms.setExact(type, timeMillis, operation)
                } catch (_: SecurityException) {
                    // Access may change between canScheduleExactAlarms() and this binder call.
                    scheduledExactly = false
                }
            }
            if (!scheduledExactly) {
                // If exact access disappeared while arming, a minute update must not consume an
                // inexact idle slot either. Only the boundary gets that fallback.
                if (delivery == RedrawDelivery.BOUNDARY) alarms.setAndAllowWhileIdle(type, timeMillis, operation)
                else alarms.set(type, timeMillis, operation)
            }
            redrawAlarms[path] = RedrawAlarm(timeMillis, scheduledExactly, delivery)
        }.onFailure { redrawAlarms.remove(path) }.isSuccess
    }

    private fun uri(vararg parts: String): Uri = Uri.Builder().scheme(SCHEDULE_URI_SCHEME).authority(context.packageName).apply { parts.forEach(::appendPath) }.build()

    fun openIntent(revision: String?, id: String? = null): PendingIntent {
        val data = uri(SCHEDULE_OPEN_PATH, revision ?: "none", id ?: "root")
        val intent = Intent().setClassName(context.packageName, "io.github.betterzslf.MainActivity")
            .setAction(context.packageName + ".schedule.OPEN").setData(data)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
    @Synchronized fun handleOpenIntent(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        if (intent.action != context.packageName + ".schedule.OPEN" || data.scheme != SCHEDULE_URI_SCHEME || data.authority != context.packageName) return false
        val parts = data.pathSegments
        if (parts.size != 3 || parts[0] != SCHEDULE_OPEN_PATH) return false
        val revision = parts[1].takeUnless { it == "none" }
        if (revision != state.ownerRevision) return false
        val id = parts[2].takeUnless { it == "root" }
        if (id != null && view(System.currentTimeMillis()).occurrences.none { it.id == id }) return false
        mutableOpenRequests.value = ScheduleNativeOpenRequest(revision, id)
        return true
    }
    @Synchronized fun consumeOpenRequest() { mutableOpenRequests.value = null }

    private fun reminderSummary(occurrence: ScheduleNativeOccurrence): String =
        NativeSchedule.notificationSummary(ScheduleWidgets.clock(occurrence.startsAtMillis), occurrence.location)

    private fun postNotification(occurrence: ScheduleNativeOccurrence, revision: String) {
        ensureChannel()
        val icon = context.resources.getIdentifier("schedule_ic_notification", "drawable", context.packageName).takeIf { it != 0 }
            ?: android.R.drawable.ic_dialog_info
        val text = reminderSummary(occurrence)
        val publicVersion = Notification.Builder(context, CHANNEL).setSmallIcon(icon).setContentTitle(NativeSchedule.REMINDER_TITLE).setContentText(NativeSchedule.OPEN_COURSE).build()
        val notification = Notification.Builder(context, CHANNEL).setSmallIcon(icon).setContentTitle(occurrence.title)
            .setContentText(text).setContentIntent(openIntent(revision, occurrence.id)).setAutoCancel(true)
            .setCategory(Notification.CATEGORY_EVENT).setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(publicVersion)
            .setOnlyAlertOnce(true).setShowWhen(true).setWhen(occurrence.startsAtMillis).build()
        runCatching { notifications.notify(TAG_PREFIX + revision + ":" + occurrence.id, 1, notification) }
    }
    private fun cancelLessonNotifications() { notifications.activeNotifications.filter { it.tag?.startsWith(TAG_PREFIX) == true }.forEach { notifications.cancel(it.tag, it.id) } }

    /** Debug-only: the live-notification decision trace. */
    fun liveTrace(): String = liveDebug.value

    private fun liveBlocksFor(view: ScheduleNativeView, nowMillis: Long): List<ScheduleLiveBlock> =
        scheduleTodayOccurrences(view.occurrences, nowMillis).map { occurrence ->
            ScheduleLiveBlock(
                id = occurrence.id, title = occurrence.title, location = occurrence.location,
                startsAtMillis = occurrence.startsAtMillis, endsAtMillis = occurrence.endsAtMillis,
                teacher = displayNames[occurrence.courseId].orEmpty(), periods = occurrence.periods,
            )
        }

    /** Last built columns, for the debug trace. */
    private var lastColumnsTrace: String = "never built"

    /**
     * Teacher names for the live card only.
     *
     * Held in memory, never in [ScheduleNativeStoredState]: the persisted seed is redacted on
     * purpose, and this is the one place the card reads them from.
     */
    private var displayNames: Map<String, String> = emptyMap()

    /**
     * Debug-only: what the live card was actually given.
     *
     * The two empty columns survived three rounds of reading the code because every layer looked
     * correct in isolation. This reports the values the card receives, so the broken layer can be
     * named instead of guessed.
     */
    fun liveCardTrace(): String = lastColumnsTrace

    private fun refreshVisibleNotifications(view: ScheduleNativeView, coveredReminder: String?) {
        val prefix = TAG_PREFIX + (view.ownerRevision ?: "") + ":"
        notifications.activeNotifications.filter { it.tag?.startsWith(TAG_PREFIX) == true }.forEach { item ->
            val id = item.tag?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)
            val occurrence = view.occurrences.firstOrNull { it.id == id && it.endsAtMillis > view.nowMillis }
            val note = item.notification
            when {
                occurrence == null || id == coveredReminder -> notifications.cancel(item.tag, item.id)
                note.`when` != occurrence.startsAtMillis ||
                    note.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() != occurrence.title ||
                    note.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() != reminderSummary(occurrence) -> {
                    // Repaint for a real timetable edit, not on every minute, alarm or screen-on.
                    postNotification(occurrence, view.ownerRevision!!)
                }
            }
        }
    }
}

/**
 * Debug-only diagnostic: why the last live-notification reconcile did or did not post.
 * Top-level and public so the debug probe (a separate module) can read it without widening
 * the internal engine type or the release-facing bridge contract.
 */
fun scheduleLiveDiagnostic(context: android.content.Context): String =
    ScheduleNativeEngine.from(context).liveTrace()

/** Debug-only: the values the live card was handed, column by column. */
fun scheduleLiveCardTrace(context: android.content.Context): String =
    runCatching { ScheduleNativeEngine.from(context).liveCardTrace() }.getOrElse { "trace failed: " + it.message }
