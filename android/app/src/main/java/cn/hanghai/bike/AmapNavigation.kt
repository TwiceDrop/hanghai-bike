package cn.hanghai.bike

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.util.Locale

internal enum class AmapMode(val label: String, val code: String) {
    Walk("步行", "2"),
    Ride("骑行", "3"),
}

internal val TravelMode.amapMode: AmapMode?
    get() =
        when (this) {
            TravelMode.Walk,
            TravelMode.Transfer -> AmapMode.Walk
            TravelMode.Ride -> AmapMode.Ride
            TravelMode.Rail -> null
        }

internal val Journey.primaryNavigationLeg: JourneyLeg?
    get() =
        legs.firstOrNull { it.mode == TravelMode.Ride }
            ?: legs.firstOrNull { it.mode.amapMode != null }

internal fun amapRouteIntent(leg: JourneyLeg): Intent {
    val mode = requireNotNull(leg.mode.amapMode)
    val from = leg.from.point
    val to = leg.to.point
    fun coordinate(value: Double) = String.format(Locale.ROOT, "%.7f", value)
    val uri =
        Uri.parse("amapuri://route/plan/")
            .buildUpon()
            .appendQueryParameter("sourceApplication", "杭海骑行")
            .appendQueryParameter("slat", coordinate(from.lat))
            .appendQueryParameter("slon", coordinate(from.lon))
            .appendQueryParameter("sname", leg.from.name)
            .appendQueryParameter("dlat", coordinate(to.lat))
            .appendQueryParameter("dlon", coordinate(to.lon))
            .appendQueryParameter("dname", leg.to.name)
            // AMap converts both OSM/WGS84 endpoints to its map datum.
            .appendQueryParameter("dev", "1")
            .appendQueryParameter("t", mode.code)
            .apply { if (mode == AmapMode.Ride) appendQueryParameter("rideType", "bike") }
            .build()
    return Intent(Intent.ACTION_VIEW, uri).setPackage("com.autonavi.minimap")
}

internal fun openAmapRoute(context: Context, leg: JourneyLeg): String? {
    return try {
        context.startActivity(amapRouteIntent(leg))
        null
    } catch (_: ActivityNotFoundException) {
        "请安装或更新高德地图，再回到路线重试。路线已保留。"
    } catch (_: SecurityException) {
        "系统未允许打开高德地图，请检查应用设置后重试。路线已保留。"
    }
}
