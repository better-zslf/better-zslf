package io.github.betterzslf.schedule

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import io.github.betterzslf.core.text.AppText.Schedule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** User-started for one lesson. Never started by an alarm, and never holds a wake lock. */
class ScheduleFlymeRefreshService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var task: Job? = null
    private var events: BroadcastReceiver? = null
    private var token: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val requested = intent?.getStringExtra(EXTRA_TOKEN) ?: run {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (requested == token && task?.isActive == true) return START_NOT_STICKY
        stopRefresh()
        val engine = ScheduleNativeEngine.from(this)
        token = requested
        val wake = Channel<Unit>(Channel.CONFLATED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { wake.trySend(Unit) }
        }
        try {
            val status = statusNotification(requested)
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, status, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIFICATION_ID, status)
            registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_ON).apply {
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(android.os.PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            }, Context.RECEIVER_NOT_EXPORTED)
            events = receiver
        } catch (_: RuntimeException) {
            engine.finishFlymeBackground(requested)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        task = scope.launch {
            try {
                val ended = engine.flymeBackgroundEndSignal(requested) ?: return@launch
                while (!ended.isCompleted) {
                    // A failed local refresh must not leave an unattended foreground service running.
                    val delay = runCatching { engine.flymeBackgroundDelay(requested) }.getOrNull() ?: break
                    // Wall time is re-read after each timeout/wake. Do not replay missed minutes.
                    val keepGoing = withTimeoutOrNull(delay) {
                        select<Boolean> {
                            ended.onAwait { false }
                            wake.onReceive { true }
                        }
                    }
                    if (keepGoing == false) break
                }
            } finally {
                engine.finishFlymeBackground(requested)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun stopRefresh() {
        events?.let { unregisterReceiver(it) }
        events = null
        task?.cancel()
        task = null
    }

    override fun onDestroy() {
        stopRefresh()
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        token?.let { ScheduleNativeEngine.from(this).finishFlymeBackground(it) }
        super.onDestroy()
    }

    private fun statusNotification(token: String): Notification {
        // This is separate from the Flyme card so its original ID, expiry and privacy stay intact.
        val stopUri = Uri.Builder().scheme(SCHEDULE_URI_SCHEME).authority(packageName)
            .appendPath(SCHEDULE_STOP_FLYME_PATH).appendPath(token).build()
        val stop = PendingIntent.getBroadcast(this, 0,
            Intent(this, ScheduleAlarmReceiver::class.java).setData(stopUri), PendingIntent.FLAG_IMMUTABLE)
        val icon = resources.getIdentifier("schedule_ic_notification", "drawable", packageName)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(if (icon == 0) android.R.drawable.ic_dialog_info else icon)
            .setContentTitle(Schedule.FLYME_BACKGROUND_TITLE)
            .setContentText(Schedule.FLYME_BACKGROUND_ACTIVE)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(null, Schedule.FLYME_BACKGROUND_STOP, stop).build())
            .build()
    }

    internal companion object {
        private const val CHANNEL = "schedule_flyme_background_v1"
        private const val NOTIFICATION_ID = 0x5C4E03
        const val EXTRA_TOKEN = "flyme-refresh-token"

        fun intent(context: Context): Intent = Intent(context, ScheduleFlymeRefreshService::class.java)

        fun statusChannelAllowed(context: Context): Boolean = context.getSystemService(NotificationManager::class.java)
            ?.getNotificationChannel(CHANNEL)?.importance?.let { it != NotificationManager.IMPORTANCE_NONE } == true

        fun ensureStatusChannel(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return false
            manager.createNotificationChannel(NotificationChannel(CHANNEL, Schedule.FLYME_BACKGROUND_TITLE,
                NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            })
            return statusChannelAllowed(context)
        }
    }
}
