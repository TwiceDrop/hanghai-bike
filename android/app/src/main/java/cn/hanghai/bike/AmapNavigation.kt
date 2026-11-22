package cn.hanghai.bike

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.util.Locale

internal fun amapRideIntent(leg: JourneyLeg): Intent {
    require(leg.mode == TravelMode.Ride)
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
            .appendQueryParameter("t", "3")
            .appendQueryParameter("rideType", "bike")
            .build()
    return Intent(Intent.ACTION_VIEW, uri).setPackage("com.autonavi.minimap")
}

internal fun openAmapRide(context: Context, leg: JourneyLeg): String? {
    return try {
        context.startActivity(amapRideIntent(leg))
        null
    } catch (_: ActivityNotFoundException) {
        "请安装或更新高德地图，再点该骑行段的「打开高德骑行」。路线已保留。"
    } catch (_: SecurityException) {
        "系统未允许打开高德地图，请检查应用设置后重试。路线已保留。"
    }
}
