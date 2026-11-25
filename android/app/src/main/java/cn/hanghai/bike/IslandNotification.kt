package cn.hanghai.bike

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings

private const val BIKE_PICTURE = "miui.focus.pic_bike"

internal enum class IslandCountdownMode(val statusHint: String) {
    XiaomiFocusIsland("已请求小米超级岛显示倒计时"),
    AndroidLiveUpdate("已请求系统实况显示倒计时"),
    StandardOngoing("已开启通知栏实时倒计时"),
    Disabled("实况通知已关闭，应用内计时继续"),
}

internal fun shortIslandChipText(remainingMs: Long): String? =
    if (remainingMs <= 0) "已超时" else null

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
    nowWallMs: Long,
    enableFloat: Boolean,
): String {
    val timerType = if (timerWhenWallMs > nowWallMs) -1 else 1
    val tTitle = jsonEscape(title)
    val tSub = jsonEscape(subtitle.take(120).trimEnd { it.isHighSurrogate() })
    val tStatus = jsonEscape(statusLabel)
    val islandTitle = if (timerType == 1) "已超时" else "待还车"
    val picture = """{"type":1,"pic":"$BIKE_PICTURE"}"""
    return buildString {
        append("""{"param_v2":{""")
        append(""""protocol":1,""")
        append(""""business":"timer",""")
        append(""""enableFloat":$enableFloat,""")
        append(""""updatable":true,""")
        append(""""ticker":"$tStatus · $tTitle",""")
        append(""""tickerPic":"$BIKE_PICTURE",""")
        append(""""aodTitle":"$islandTitle","aodPic":"$BIKE_PICTURE",""")
        append(""""baseInfo":{"type":2,"title":"$tTitle","content":"$tSub","subContent":"$tStatus"},""")
        append(""""param_island":{"islandProperty":1,""")
        append(""""smallIslandArea":{"picInfo":$picture},""")
        append(""""bigIslandArea":{""")
        append(""""imageTextInfoLeft":{"type":1,"picInfo":$picture,"textInfo":{"title":"$islandTitle"}},""")
        append(
            """"sameWidthDigitInfo":{"timerInfo":{"timerType":$timerType,"timerWhen":$timerWhenWallMs,"timerTotal":0,"timerSystemCurrent":$nowWallMs}}"""
        )
        append("}}")
        append("}}")
    }
}

internal fun canUseXiaomiIsland(context: Context): Boolean =
    try {
        val resolver = context.contentResolver
        if (Settings.System.getInt(resolver, "notification_focus_protocol", 0) < 3) {
            false
        } else {
            val uri = Uri.parse("content://miui.statusbar.notification.public")
            val extras = Bundle().apply { putString("package", context.packageName) }
            resolver.call(uri, "canShowFocus", null, extras)?.getBoolean("canShowFocus", false) == true
        }
    } catch (_: Exception) {
        false
    }

internal fun canPostPromotedUpdate(manager: NotificationManager, notification: Notification): Boolean =
    Build.VERSION.SDK_INT >= 36 &&
        runCatching {
            manager.canPostPromotedNotifications() && notification.hasPromotableCharacteristics()
        }.getOrDefault(false)

internal fun attachHyperIslandExtras(
    context: Context,
    builder: Notification.Builder,
    title: String,
    subtitle: String,
    statusLabel: String,
    endWallMs: Long,
    nowWallMs: Long,
    enableFloat: Boolean,
) {
    val pics = Bundle().apply {
        putParcelable(BIKE_PICTURE, Icon.createWithResource(context, R.drawable.ic_bike_timer))
    }
    val json =
        buildHyperIslandParamJson(
            title = title,
            subtitle = subtitle,
            statusLabel = statusLabel,
            timerWhenWallMs = endWallMs,
            nowWallMs = nowWallMs,
            enableFloat = enableFloat,
        )
    builder.addExtras(Bundle().apply {
        putString("miui.focus.param", json)
        putBundle("miui.focus.pics", pics)
    })
}
