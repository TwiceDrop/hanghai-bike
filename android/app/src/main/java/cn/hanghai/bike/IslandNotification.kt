package cn.hanghai.bike

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import kotlin.math.ceil

internal enum class IslandCountdownMode(val statusHint: String) {
    XiaomiFocusIsland("已开启通知栏与小米超级岛倒计时"),
    AndroidLiveUpdate("已开启系统实况倒计时"),
    StandardOngoing("已开启通知栏实时倒计时"),
    Disabled("未授权通知，仅在应用内显示计时"),
}

internal fun shortIslandChipText(remainingMs: Long, due: Boolean): String {
    if (remainingMs < 0) return "已超时"
    if (due) return "快还车"
    val mins = ceil(remainingMs / 60_000.0).toInt().coerceAtLeast(1)
    return "剩${mins}分"
}

internal fun jsonEscape(value: String): String =
    buildString(value.length + 8) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch < ' ') append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
    }

/**
 * Pure Kotlin serializer for Xiaomi HyperOS Focus / Super Island (`miui.focus.param` v2), keeping
 * pure JVM tests independent of `android.jar` JSON stubs.
 */
internal fun buildHyperIslandParamJson(
    title: String,
    subtitle: String,
    statusLabel: String,
    timerWhenWallMs: Long,
    timerTotalMs: Long,
    nowWallMs: Long,
    enableFloat: Boolean,
): String {
    val timerType = if (timerWhenWallMs >= nowWallMs) -1 else 1
    val safeTotal = timerTotalMs.coerceAtLeast(1L)
    val tTitle = jsonEscape(title)
    val tSub = jsonEscape(subtitle)
    val tStatus = jsonEscape(statusLabel)
    return buildString {
        append("""{"param_v2":{""")
        append(""""protocol":1,""")
        append(""""business":"timer",""")
        append(""""enableFloat":$enableFloat,""")
        append(""""updatable":true,""")
        append(""""ticker":"$tStatus · $tTitle",""")
        append(""""baseInfo":{"type":2,"title":"$tTitle","content":"$tSub","subContent":"$tStatus"},""")
        append(""""param_island":{"islandProperty":1,""")
        append(""""smallIslandArea":{""")
        append(""""picInfo":{"type":1,"pic":"miui.focus.pic_bike"},""")
        append(
            """"sameWidthDigitInfo":{"timerInfo":{"timerType":$timerType,"timerWhen":$timerWhenWallMs,"timerTotal":$safeTotal,"timerSystemCurrent":$nowWallMs}}"""
        )
        append("},")
        append(""""bigIslandArea":{""")
        append(""""imageTextInfoLeft":{"type":1,"picInfo":{"type":1,"pic":"miui.focus.pic_bike"},"textInfo":{"frontTitle":"$tStatus","title":"$tTitle","content":"$tSub"}},""")
        append(
            """"sameWidthDigitInfo":{"timerInfo":{"timerType":$timerType,"timerWhen":$timerWhenWallMs,"timerTotal":$safeTotal,"timerSystemCurrent":$nowWallMs}}"""
        )
        append("}}")
        append("}}")
    }
}

internal fun hasXiaomiFocusPermission(context: Context): Boolean =
    try {
        val uri = Uri.parse("content://miui.statusbar.notification.public")
        val extras = Bundle().apply { putString("package", context.packageName) }
        val result = context.contentResolver.call(uri, "canShowFocus", null, extras)
        result?.getBoolean("canShowFocus", false) == true
    } catch (_: Exception) {
        false
    }

internal fun canPostPromotedUpdates(manager: NotificationManager?): Boolean =
    Build.VERSION.SDK_INT >= 36 &&
        manager != null &&
        runCatching { manager.canPostPromotedNotifications() }.getOrDefault(false)

internal fun resolveIslandCountdownMode(
    context: Context,
    manager: NotificationManager?,
    notificationsEnabled: Boolean,
): IslandCountdownMode {
    if (!notificationsEnabled) return IslandCountdownMode.Disabled
    if (hasXiaomiFocusPermission(context)) return IslandCountdownMode.XiaomiFocusIsland
    if (canPostPromotedUpdates(manager)) return IslandCountdownMode.AndroidLiveUpdate
    return IslandCountdownMode.StandardOngoing
}

internal fun attachHyperIslandExtras(
    context: Context,
    builder: Notification.Builder,
    title: String,
    subtitle: String,
    statusLabel: String,
    endWallMs: Long,
    totalMs: Long,
    nowWallMs: Long,
    enableFloat: Boolean,
) {
    val pics = Bundle().apply {
        putParcelable("miui.focus.pic_bike", Icon.createWithResource(context, R.drawable.ic_bike_timer))
    }
    val json =
        buildHyperIslandParamJson(
            title = title,
            subtitle = subtitle,
            statusLabel = statusLabel,
            timerWhenWallMs = endWallMs,
            timerTotalMs = totalMs,
            nowWallMs = nowWallMs,
            enableFloat = enableFloat,
        )
    val extras = Bundle().apply { putString("miui.focus.param", json) }
    builder.addExtras(pics)
    builder.addExtras(extras)
}
