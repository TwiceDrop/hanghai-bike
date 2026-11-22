package cn.hanghai.bike

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.*

private val decimal = """[+-]?\d{1,3}(?:\.\d+)?"""
private val pairPattern = Regex("""^\s*($decimal)\s*[,，;；\s]\s*($decimal)\s*$""")
private val linkPattern = Regex("""https?://[^\s【】<>「」"。，]+""", RegexOption.IGNORE_CASE)
private val allowedHosts =
    setOf(
        "surl.amap.com",
        "uri.amap.com",
        "www.amap.com",
        "amap.com",
        "ditu.amap.com",
        "m.amap.com",
        "wb.amap.com",
    )

private fun trusted(uri: Uri) =
    uri.scheme == "https" &&
        uri.host?.lowercase() in allowedHosts &&
        uri.userInfo == null &&
        uri.port in listOf(-1, 443)

internal fun mapShareLink(text: String): Uri? =
    linkPattern
        .findAll(text)
        .map {
            Uri.parse(it.value.trimEnd(')', '）', ']', '】', '.', ',', '、')).let { uri ->
                if (uri.scheme == "http") uri.buildUpon().scheme("https").build() else uri
            }
        }
        .firstOrNull(::trusted)

private fun GeoPoint.wgsFromAmap(): GeoPoint {
    fun delta(p: GeoPoint): GeoPoint {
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
    var guess = this
    repeat(4) {
        val offset = delta(guess)
        guess = GeoPoint(lon - offset.lon, lat - offset.lat)
    }
    return guess
}

private fun pointPlace(x: String?, y: String?, gcj: Boolean, name: String?): Place? {
    val first = x?.toDoubleOrNull() ?: return null
    val second = y?.toDoubleOrNull() ?: return null
    val point = GeoPoint(first, second)
    if (point.lon !in 118.0..121.1 || point.lat !in 29.0..31.0) return null
    val label =
        name?.trim()?.take(100)?.takeIf { it.isNotEmpty() }
            ?: String.format(Locale.ROOT, "坐标 %.5f, %.5f", first, second)
    return Place(if (gcj) point.wgsFromAmap() else point, label)
}

private fun sharedName(text: String) = Regex("【([^】]{1,100})】").find(text)?.groupValues?.get(1)

internal fun parseMapPlace(text: String, rawGcj: Boolean = true): Place? {
    val input = text.trim()
    pairPattern.matchEntire(input)?.destructured?.let { (a, b) ->
        return pointPlace(a, b, rawGcj, null) ?: pointPlace(b, a, rawGcj, null)
    }
    val uri = mapShareLink(input) ?: return null
    return parsePin(uri, sharedName(input))
}

private fun parsePin(uri: Uri, name: String?): Place? {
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

/** Follow only AMap's HTTPS share redirects. No account, key or device location is sent. */
internal fun resolveMapShare(text: String): Place? {
    parseMapPlace(text)?.let {
        return it
    }
    var uri = mapShareLink(text) ?: return null
    val label = sharedName(text)
    repeat(6) {
        if (!trusted(uri) || Thread.currentThread().isInterrupted) return null
        parsePin(uri, label)?.let {
            return it
        }
        val conn = URL(uri.toString()).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 3500
            conn.readTimeout = 4000
            conn.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36",
            )
            conn.instanceFollowRedirects = false
            if (conn.responseCode in 300..399) {
                val next = conn.getHeaderField("Location") ?: return null
                uri = Uri.parse(URL(URL(uri.toString()), next).toString())
            } else {
                if (conn.responseCode != 200 || conn.contentLength > 512_000) return null
                val body =
                    conn.inputStream.bufferedReader().use { r ->
                        val buf = CharArray(4096)
                        buildString {
                            while (length < 512_000) {
                                val count = r.read(buf)
                                if (count < 0) break
                                append(buf, 0, count)
                            }
                        }
                    }
                val html = body.replace("&amp;", "&").replace("\\/", "/")
                for (match in linkPattern.findAll(html).take(60)) {
                    parsePin(Uri.parse(match.value), label)?.let {
                        return it
                    }
                }
                return null
            }
        } finally {
            conn.disconnect()
        }
    }
    return null
}

internal fun searchAmap(context: Context, text: String, point: GeoPoint): Boolean {
    val uri =
        Uri.parse("androidamap://arroundpoi")
            .buildUpon()
            .appendQueryParameter("sourceApplication", "杭海骑行")
            .appendQueryParameter("keywords", text)
            .appendQueryParameter("lat", point.lat.toString())
            .appendQueryParameter("lon", point.lon.toString())
            .appendQueryParameter("dev", "1")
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

    private fun read(): List<Place> {
        val rows = org.json.JSONArray(prefs.getString("places", "[]"))
        return List(rows.length()) {
            val item = rows.getJSONArray(it)
            Place(GeoPoint(item.getDouble(1), item.getDouble(2)), item.getString(0))
        }
    }

    fun remember(place: Place) {
        val entries = (listOf(place) + read()).distinctBy { it.name to it.point }.take(60)
        val rows = org.json.JSONArray()
        for (p in entries) rows.put(org.json.JSONArray(listOf(p.name, p.point.lon, p.point.lat)))
        prefs.edit().putString("places", rows.toString()).apply()
    }

    fun matches(query: String): List<Place> {
        val key = searchKey(query)
        return read().filter { searchKey(it.name).contains(key) }.take(if (key.isBlank()) 3 else 6)
    }
}
