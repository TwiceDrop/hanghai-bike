package cn.hanghai.bike

import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import java.util.Locale
import kotlin.math.abs
import org.json.JSONArray

private const val MINUTE_MS = 60_000L
private const val CHANNEL_ID = "ride_return"
private const val CHANNEL_LIVE_ID = "ride_return_live"
private const val REMINDER_ID = 610
private const val LIVE_ID = 611
private const val START = "started_elapsed"
private const val FOLLOWING = "following_targets"
private const val NOTIFIED = "notified"
private const val ACTION_EXPIRE = "cn.hanghai.bike.action.EXPIRE_TIMER"
private const val ACTION_RESET = "cn.hanghai.bike.action.RESET_TIMER"
private const val ACTION_STOP = "cn.hanghai.bike.action.STOP_TIMER"

internal data class RideTimerSnapshot(
    val startedElapsedMs: Long,
    val startedWallMs: Long,
    val limitMinutes: Int,
    val warnBeforeMinutes: Int = 5,
    val targetStation: String? = null,
    val notified: Boolean = false,
    val followingTargets: List<String> = emptyList(),
) {
    val remindAfterMs: Long
        get() = (limitMinutes - warnBeforeMinutes).coerceAtLeast(1) * MINUTE_MS

    fun remainingLimitMs(nowElapsedMs: Long) =
        limitMinutes * MINUTE_MS - (nowElapsedMs - startedElapsedMs)

    fun reminderDue(nowElapsedMs: Long) = nowElapsedMs - startedElapsedMs >= remindAfterMs

    fun acceptsAlarm(expectedStart: Long, nowElapsedMs: Long) =
        !notified && expectedStart == startedElapsedMs && reminderDue(nowElapsedMs)

    fun acceptsExpiry(expectedStart: Long, nowElapsedMs: Long) =
        expectedStart == startedElapsedMs && remainingLimitMs(nowElapsedMs) <= 0

    fun isValidForClock(nowElapsedMs: Long, nowWallMs: Long): Boolean {
        if (
            startedElapsedMs < 0 ||
                startedWallMs < 0 ||
                nowElapsedMs < startedElapsedMs ||
                nowWallMs < 0
        )
            return false
        val elapsed = nowElapsedMs - startedElapsedMs
        val wall = nowWallMs - startedWallMs
        // Allow small network time corrections. A larger discrepancy invalidates the rental clock.
        return abs(elapsed.toDouble() - wall.toDouble()) <= 2 * MINUTE_MS
    }
}

internal fun formatTimerDuration(millis: Long): String {
    val seconds = abs(millis / 1000) + if (millis > 0 && millis % 1000 != 0L) 1 else 0
    val time = String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
    return if (millis < 0) "已超时 $time" else time
}

internal class RideTimerStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("ride_timer", Context.MODE_PRIVATE)
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    var islandMode = IslandCountdownMode.Disabled
        private set

    fun observeRentalChanges(onChange: (RideTimerSnapshot?) -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == START || key == NOTIFIED || key == FOLLOWING || key == null) {
                onChange(readValid())
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private fun readFollowing(): List<String> =
        runCatching {
            val saved = JSONArray(prefs.getString(FOLLOWING, "[]") ?: "[]")
            List(saved.length()) { saved.getString(it) }
        }.getOrDefault(emptyList())

    private fun bootCount() =
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)

    private fun readValid(): RideTimerSnapshot? {
        if (!prefs.contains(START)) return null
        val snapshot =
            RideTimerSnapshot(
                prefs.getLong(START, -1),
                prefs.getLong("started_wall", -1),
                prefs.getInt("limit", 0),
                prefs.getInt("warn", 5),
                prefs.getString("target", null),
                prefs.getBoolean(NOTIFIED, false),
                readFollowing(),
            )
        val previousBoot = prefs.getInt("boot", -1)
        val boot = bootCount()
        if (
            snapshot.limitMinutes <= 0 ||
                (boot >= 0 && previousBoot >= 0 && previousBoot != boot) ||
                !snapshot.isValidForClock(SystemClock.elapsedRealtime(), System.currentTimeMillis())
        ) {
            stop()
            return null
        }
        return snapshot
    }

    fun start(limitMinutes: Int, targetStation: String?, following: List<String> = emptyList()): RideTimerSnapshot {
        require(limitMinutes > 0)
        val timer =
            RideTimerSnapshot(
                SystemClock.elapsedRealtime(),
                System.currentTimeMillis(),
                limitMinutes,
                targetStation = targetStation,
                followingTargets = following,
            )
        prefs
            .edit()
            .putLong(START, timer.startedElapsedMs)
            .putLong("started_wall", timer.startedWallMs)
            .putInt("limit", timer.limitMinutes)
            .putInt("warn", timer.warnBeforeMinutes)
            .putString("target", timer.targetStation)
            .putString(FOLLOWING, JSONArray(following).toString())
            .putInt("boot", bootCount())
            .putBoolean(NOTIFIED, false)
            .apply()
        notifications?.cancel(REMINDER_ID)
        ensureChannels()
        schedule(timer)
        publishLiveIsland(timer, due = false, enableFloat = true)
        return timer
    }

    fun updateFollowingTargets(timer: RideTimerSnapshot, following: List<String>) {
        if (prefs.getLong(START, -1) != timer.startedElapsedMs) return
        val encoded = JSONArray(following).toString()
        if (prefs.getString(FOLLOWING, null) != encoded) {
            prefs.edit().putString(FOLLOWING, encoded).apply()
        }
    }

    fun reset(timer: RideTimerSnapshot, limitMinutes: Int = timer.limitMinutes): RideTimerSnapshot? {
        val current = readValid() ?: return null
        if (current.startedElapsedMs != timer.startedElapsedMs) return current
        val following = current.followingTargets
        return start(limitMinutes, following.firstOrNull() ?: current.targetStation, following.drop(1))
    }

    fun stop() {
        // Explicit removals notify listeners about START even on Android 8–10.
        prefs.edit().also { edit -> prefs.all.keys.forEach { edit.remove(it) } }.apply()
        for (action in listOf(null, ACTION_EXPIRE)) {
            alarmIntent(action, 0L, PendingIntent.FLAG_NO_CREATE)?.let {
                alarms?.cancel(it)
                it.cancel()
            }
        }
        notifications?.cancel(REMINDER_ID)
        notifications?.cancel(LIVE_ID)
        islandMode = IslandCountdownMode.Disabled
    }

    fun restore(): RideTimerSnapshot? {
        val timer = readValid() ?: return null
        ensureChannels()
        schedule(timer)
        if (timer.notified) {
            publishLiveIsland(timer, due = true, enableFloat = false)
            return timer
        }
        if (timer.reminderDue(SystemClock.elapsedRealtime())) {
            val updated = notifyReturn(timer)
            publishLiveIsland(updated, due = true, enableFloat = false)
            return updated
        }
        publishLiveIsland(timer, due = false, enableFloat = false)
        return timer
    }

    private fun ensureChannels() {
        val manager = notifications ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "免费还车提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_LIVE_ID, "上岛与通知栏实况倒计时", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        )
    }

    private fun alarmIntent(action: String?, started: Long, flags: Int): PendingIntent? =
        PendingIntent.getBroadcast(
            context, REMINDER_ID,
            Intent(context, RideTimerReceiver::class.java).setAction(action).putExtra(START, started),
            flags or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun schedule(timer: RideTimerSnapshot) {
        val now = SystemClock.elapsedRealtime()
        if (!timer.notified && !timer.reminderDue(now))
            scheduleAt(timer.startedElapsedMs, timer.remindAfterMs, null)
        if (timer.remainingLimitMs(now) > 0)
            scheduleAt(timer.startedElapsedMs, timer.limitMinutes * MINUTE_MS, ACTION_EXPIRE)
    }

    private fun scheduleAt(started: Long, delayMs: Long, action: String?) {
        val manager = alarms ?: return
        val alarm = alarmIntent(action, started, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        val at = started + delayMs
        try {
            if (Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms()) {
                manager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, alarm)
                return
            }
        } catch (_: SecurityException) {
            // Exact-alarm access can change between the check and the scheduling call.
        }
        manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, alarm)
    }

    fun onAlarm(startedElapsedMs: Long, expiry: Boolean) {
        val timer = readValid() ?: return
        val now = SystemClock.elapsedRealtime()
        if (expiry) {
            if (timer.acceptsExpiry(startedElapsedMs, now))
                publishLiveIsland(timer, due = true, enableFloat = false)
        } else if (timer.acceptsAlarm(startedElapsedMs, now)) {
            val updated = notifyReturn(timer)
            publishLiveIsland(updated, due = true, enableFloat = true)
        }
    }

    fun onNotificationAction(action: String?, started: Long) {
        val timer = readValid() ?: return
        if (timer.startedElapsedMs != started) return
        when (action) {
            ACTION_RESET -> reset(timer)
            ACTION_STOP -> stop()
        }
    }

    private fun channelEnabled(id: String) = canNotify() &&
        (notifications?.getNotificationChannel(id)?.importance ?: NotificationManager.IMPORTANCE_NONE) >
            NotificationManager.IMPORTANCE_NONE

    fun remindersEnabled() = channelEnabled(CHANNEL_ID)

    fun needsExactAlarmAccess(): Boolean =
        Build.VERSION.SDK_INT >= 31 && alarms?.canScheduleExactAlarms() == false

    private fun openAppIntent(): PendingIntent =
        PendingIntent.getActivity(
            context,
            REMINDER_ID,
            Intent(context, MainActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun actionIntent(action: String, code: Int, started: Long): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            code,
            Intent(context, RideTimerReceiver::class.java).setAction(action).putExtra(START, started),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun canNotify(): Boolean {
        if (
            Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        )
            return false
        return notifications?.areNotificationsEnabled() == true
    }

    private fun publishLiveIsland(
        timer: RideTimerSnapshot,
        due: Boolean,
        enableFloat: Boolean,
    ) {
        islandMode = IslandCountdownMode.Disabled
        val manager = notifications ?: return
        if (!channelEnabled(CHANNEL_LIVE_ID)) return
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val remainingMs = timer.remainingLimitMs(nowElapsed)
        val isDue = due || timer.reminderDue(nowElapsed)
        val endWallMs = nowWall + remainingMs
        val statusLabel =
            when {
                remainingMs <= 0 -> "已超免费时长"
                isDue -> "准备还车"
                else -> "免费骑行中"
            }
        val title =
            when {
                remainingMs <= 0 -> "免费还车 · 已超时"
                isDue -> "即将超时 · 请尽快还车"
                else -> "免费还车倒计时 · ${timer.limitMinutes} 分钟上限"
            }
        val subtitle = timer.targetStation?.let { "目标还车点 · $it" } ?: "记得及时还车再借"
        val resetAction =
            Notification.Action.Builder(null, "还车再借", actionIntent(ACTION_RESET, LIVE_ID + 1, timer.startedElapsedMs)).build()
        val stopAction =
            Notification.Action.Builder(null, "停止计时", actionIntent(ACTION_STOP, LIVE_ID + 2, timer.startedElapsedMs)).build()
        val builder =
            Notification.Builder(context, CHANNEL_LIVE_ID)
                .setSmallIcon(R.drawable.ic_bike_timer)
                .setContentTitle(title)
                .setContentText(subtitle)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setWhen(endWallMs)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(remainingMs > 0)
                .setContentIntent(openAppIntent())
                .addAction(resetAction)
                .addAction(stopAction)
        if (Build.VERSION.SDK_INT >= 36) {
            // Same public extras contract used by AndroidX NotificationCompat.
            builder.extras.putBoolean("android.requestPromotedOngoing", true)
            // Let the platform render the countdown through the warning period as well.
            builder.setShortCriticalText(shortIslandChipText(remainingMs))
        }
        val xiaomiFocus = canUseXiaomiIsland(context)
        if (xiaomiFocus) {
            attachHyperIslandExtras(
                context = context,
                builder = builder,
                title = title,
                subtitle = subtitle,
                statusLabel = statusLabel,
                endWallMs = endWallMs,
                nowWallMs = nowWall,
                enableFloat = enableFloat,
            )
        }
        val notification = builder.build()
        try {
            manager.notify(LIVE_ID, notification)
        } catch (_: SecurityException) {
            // Permission may have been revoked between check and notify.
            return
        }
        islandMode = when {
            xiaomiFocus -> IslandCountdownMode.XiaomiFocusIsland
            canPostPromotedUpdate(manager, notification) -> IslandCountdownMode.AndroidLiveUpdate
            else -> IslandCountdownMode.StandardOngoing
        }
    }

    private fun notifyReturn(timer: RideTimerSnapshot): RideTimerSnapshot {
        val manager = notifications ?: return timer
        if (!remindersEnabled()) return timer
        val target = timer.targetStation?.let { "请到「$it」还车。" } ?: "请就近还车。"
        val remaining = timer.remainingLimitMs(SystemClock.elapsedRealtime())
        val status =
            if (remaining > 0) "剩余 ${formatTimerDuration(remaining)}"
            else formatTimerDuration(remaining)
        val notification =
            Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_bike_timer)
                .setContentTitle("免费还车提醒 · 上限 ${timer.limitMinutes} 分钟")
                .setContentText("$status，$target")
                .setCategory(Notification.CATEGORY_REMINDER)
                .setContentIntent(openAppIntent())
                .setAutoCancel(true)
                .build()
        try {
            manager.notify(REMINDER_ID, notification)
        } catch (_: SecurityException) {
            return timer
        }
        prefs.edit().putBoolean(NOTIFIED, true).apply()
        return timer.copy(notified = true)
    }
}

class RideTimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = RideTimerStore(context)
        when (intent.action) {
            ACTION_RESET,
            ACTION_STOP -> store.onNotificationAction(intent.action, intent.getLongExtra(START, -1L))
            ACTION_EXPIRE, null -> store.onAlarm(intent.getLongExtra(START, -1L), intent.action == ACTION_EXPIRE)
        }
    }
}
