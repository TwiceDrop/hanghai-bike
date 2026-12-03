package cn.hanghai.bike

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.util.Locale
import kotlin.math.*

private val decimal = """[+-]?\d{1,3}(?:\.\d+)?"""
private val pairPattern = Regex("""^\s*($decimal)\s*[,，;；\s]\s*($decimal)\s*$""")
private val linkPattern = Regex("""https?://[^\s【】<>「」"。，]+""", RegexOption.IGNORE_CASE)
private val allowedHosts =
    setOf(
        "surl.amap.com",
        "f.amap.com",
        "uri.amap.com",
        "www.amap.com",
        "amap.com",
        "ditu.amap.com",
        "m.amap.com",
        "wb.amap.com",
    )

internal fun trusted(uri: Uri) =
    uri.scheme.equals("https", ignoreCase = true) &&
        uri.host?.lowercase(Locale.ROOT) in allowedHosts &&
        uri.userInfo == null &&
        uri.port in listOf(-1, 443)

internal fun Uri.upgradeHttp(): Uri =
    if (scheme.equals("http", ignoreCase = true)) buildUpon().scheme("https").build() else this

internal fun mapShareLink(text: String): Uri? =
    linkPattern
        .findAll(text)
        .map { Uri.parse(it.value.trimEnd(')', '）', ']', '】', '.', ',', '、')).upgradeHttp() }
        .firstOrNull(::trusted)

private fun amapOffset(p: GeoPoint): GeoPoint {
    val x = p.lon - 105
    val y = p.lat - 35
    val common = 2.0 / 3 * (20 * sin(6 * x * PI) + 20 * sin(2 * x * PI))
    val dy =
        -100 +
            2 * x +
            3 * y +
            .2 * y * y +
            .1 * x * y +
            .2 * sqrt(abs(x)) +
            common +
            2.0 / 3 *
                (20 * sin(y * PI) +
                    40 * sin(y * PI / 3) +
                    160 * sin(y * PI / 12) +
                    320 * sin(y * PI / 30))
    val dx =
        300 +
            x +
            2 * y +
            .1 * x * x +
            .1 * x * y +
            .1 * sqrt(abs(x)) +
            common +
            2.0 / 3 *
                (20 * sin(x * PI) +
                    40 * sin(x * PI / 3) +
                    150 * sin(x * PI / 12) +
                    300 * sin(x * PI / 30))
    val radians = Math.toRadians(p.lat)
    val ecc = .00669342162296594323
    val magic = 1 - ecc * sin(radians).pow(2)
    return GeoPoint(
        Math.toDegrees(dx * sqrt(magic) / (6378245 * cos(radians))),
        Math.toDegrees(dy * magic.pow(1.5) / (6378245 * (1 - ecc))),
    )
}

internal fun GeoPoint.forAmap(): GeoPoint {
    val offset = amapOffset(this)
    return GeoPoint(lon + offset.lon, lat + offset.lat)
}

internal fun GeoPoint.wgsFromAmap(): GeoPoint {
    var guess = this
    repeat(4) {
        val offset = amapOffset(guess)
        guess = GeoPoint(lon - offset.lon, lat - offset.lat)
    }
    return guess
}

internal fun pointPlace(x: String?, y: String?, gcj: Boolean, name: String?): Place? {
    val first = x?.toDoubleOrNull() ?: return null
    val second = y?.toDoubleOrNull() ?: return null
    val point = GeoPoint(first, second)
    if (!regionalBounds.contains(point)) return null
    val label =
        name?.trim()?.take(100)?.takeIf { it.isNotEmpty() }
            ?: String.format(Locale.ROOT, "坐标 %.5f, %.5f", first, second)
    return Place(if (gcj) point.wgsFromAmap() else point, label)
}

internal fun sharedName(text: String) = Regex("【([^】]{1,100})】").find(text)?.groupValues?.get(1)

internal fun parseMapPlace(text: String, rawGcj: Boolean = true): Place? {
    val input = text.trim()
    pairPattern.matchEntire(input)?.destructured?.let { (a, b) ->
        return pointPlace(a, b, rawGcj, null) ?: pointPlace(b, a, rawGcj, null)
    }
    val uri = mapShareLink(input) ?: return null
    return parsePin(uri, sharedName(input))
}

internal fun parsePin(uri: Uri, name: String?): Place? {
    if (!trusted(uri)) return null
    val params = uri.queryParameterNames.associateWith { uri.getQueryParameter(it).orEmpty() }
    val label = params["poiname"] ?: params["name"] ?: name
    for (key in listOf("p", "q")) {
        val fields = params[key]?.split(",") ?: continue
        val offset = if (key == "p") 1 else 0
        val title = label ?: fields.getOrNull(offset + 2)
        pointPlace(fields.getOrNull(offset + 1), fields.getOrNull(offset), true, title)?.let {
            return it
        }
    }
    for (key in listOf("position", "lnglat", "location", "center")) {
        // A general map/search centre is not necessarily the shared shop.
        if (key == "center" && !uri.path.orEmpty().contains("marker")) continue
        val pair = params[key]?.let(pairPattern::matchEntire) ?: continue
        pointPlace(
                pair.groupValues[1],
                pair.groupValues[2],
                params["coordinate"]?.lowercase() != "wgs84",
                label,
            )
            ?.let {
                return it
            }
    }
    val marker = params["markers"]?.split(",")
    if (marker != null && marker.size >= 2)
        pointPlace(marker[0], marker[1], true, label ?: marker.getOrNull(2))?.let {
            return it
        }
    return pointPlace(
        params["longitude"] ?: params["lon"] ?: params["lng"],
        params["latitude"] ?: params["lat"],
        true,
        label,
    )
}

internal fun searchAmap(context: Context, text: String, point: GeoPoint? = null): Boolean {
    val uri =
        Uri.parse("androidamap://arroundpoi")
            .buildUpon()
            .appendQueryParameter("sourceApplication", "杭海骑行")
            .appendQueryParameter("keywords", text)
            .apply {
                if (point != null) {
                    appendQueryParameter("lat", point.lat.toString())
                    appendQueryParameter("lon", point.lon.toString())
                    appendQueryParameter("dev", "1")
                }
            }
            .build()
    return try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage("com.autonavi.minimap"))
        true
    } catch (_: android.content.ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

internal class ImportedShops(context: Context) {
    private val prefs = context.getSharedPreferences("imported_places", Context.MODE_PRIVATE)

    fun all(): List<Place> {
        val rows =
            try {
                org.json.JSONArray(prefs.getString("places", "[]"))
            } catch (_: org.json.JSONException) {
                return emptyList()
            }
        return buildList {
            for (i in 0 until rows.length()) {
                val row = rows.optJSONArray(i) ?: continue
                val name = (row.opt(0) as? String)?.takeIf { it.isNotBlank() } ?: continue
                val lon = row.optDouble(1)
                val lat = row.optDouble(2)
                val stationId =
                    if (row.length() > 3 && !row.isNull(3))
                        row.optString(3).takeIf { it.isNotBlank() }
                    else null
                if (lon in -180.0..180.0 && lat in -90.0..90.0)
                    add(Place(GeoPoint(lon, lat), name, stationId))
            }
        }
    }

    fun rebind(snapshot: StationSnapshot): List<Place> {
        val previous = all()
        val oldBase = prefs.getString("station_base_id", null)
        val next = previous.map { snapshot.resolve(it, oldBase) }
        if (previous != next || oldBase != snapshot.baseId) write(next, snapshot.baseId)
        return next
    }

    fun remember(place: Place) {
        write((listOf(place) + all()).distinctBy { Triple(it.name, it.point, it.stationId) }.take(60))
    }

    fun remove(place: Place): List<Place> {
        val remaining =
            all().filterNot {
                it.name == place.name && it.point == place.point && it.stationId == place.stationId
            }
        write(remaining)
        return remaining
    }

    private fun write(entries: List<Place>, baseId: String? = null) {
        val rows = org.json.JSONArray()
        for (p in entries) {
            val row = org.json.JSONArray(listOf(p.name, p.point.lon, p.point.lat))
            if (p.stationId != null) row.put(p.stationId)
            rows.put(row)
        }
        val editor = prefs.edit().putString("places", rows.toString())
        if (baseId != null) editor.putString("station_base_id", baseId)
        editor.apply()
    }
}
