package cn.hanghai.bike

import android.os.SystemClock
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.time.ZonedDateTime
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONException
import org.json.JSONObject

/**
 * One instance per configured key; neither credentials nor trip coordinates are logged or persisted
 * here.
 */
internal class TaxiEstimates(
    private val key: String,
    private val fetch: (TaxiSegment, String) -> List<DriveEstimate> = ::fetchDriving,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private data class Entry(val at: Long, val routes: List<DriveEstimate>)

    private val cache = LinkedHashMap<Pair<GeoPoint, GeoPoint>, Entry>(64, .75f, true)
    private val permits = Semaphore(2)
    private val tariff = TaxiTariff()

    suspend fun enhance(
        options: List<MixedOption>,
        now: ZonedDateTime,
        refresh: Boolean,
    ): List<MixedOption> {
        if (key.isBlank()) return options
        val segments = options.mapNotNull { it.taxi }.distinct().take(5)
        val quotes = coroutineScope {
            segments
                .map { segment ->
                    async {
                        val estimate = lookup(segment, refresh)
                        segment to estimate.map { tariff.road(it, now) }
                    }
                }
                .awaitAll()
                .toMap()
        }
        return options.map { option ->
            quotes[option.taxi]
                ?.takeIf { it.isNotEmpty() }
                ?.let { option.copy(roads = it, roadIndex = 0) } ?: option
        }
    }

    private suspend fun lookup(segment: TaxiSegment, refresh: Boolean): List<DriveEstimate> =
        permits.withPermit {
            val id = segment.pickup.point to segment.dropoff.point
            if (!refresh)
                synchronized(cache) { cache[id] }
                    ?.takeIf { clock() - it.at in 0 until 300_000L }
                    ?.let {
                        return@withPermit it.routes
                    }
            val value =
                try {
                    runInterruptible(Dispatchers.IO) { fetch(segment, key) }
                } catch (_: IOException) {
                    emptyList()
                } catch (_: SecurityException) {
                    emptyList()
                } catch (_: JSONException) {
                    emptyList()
                }
            if (value.isNotEmpty())
                synchronized(cache) {
                    cache[id] = Entry(clock(), value)
                    if (cache.size > 64) cache.remove(cache.keys.first())
                }
            value
        }
}

internal fun drivingUrl(segment: TaxiSegment, key: String): URL {
    fun coordinate(p: GeoPoint) =
        p.forAmap().let { String.format(Locale.ROOT, "%.6f,%.6f", it.lon, it.lat) }
    return URL(
        "https://restapi.amap.com/v3/direction/driving?origin=" +
            coordinate(segment.pickup.point) +
            "&destination=" +
            coordinate(segment.dropoff.point) +
            "&strategy=5&extensions=all&output=json&key=" +
            URLEncoder.encode(key, "UTF-8")
    )
}

private fun fetchDriving(segment: TaxiSegment, key: String): List<DriveEstimate> {
    val connection = drivingUrl(segment, key).openConnection() as HttpsURLConnection
    return try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 3500
        connection.readTimeout = 4500
        connection.useCaches = false
        if (connection.responseCode != 200) return emptyList()
        val bytes = connection.inputStream.use { readStationBytes(it, 2 * 1024 * 1024) }
        parseDriving(bytes.toString(Charsets.UTF_8)).filter {
            it.points.first().distanceTo(segment.pickup.point) <= 600 &&
                it.points.last().distanceTo(segment.dropoff.point) <= 600
        }
    } catch (_: IllegalArgumentException) {
        emptyList() // oversized or malformed response
    } finally {
        connection.disconnect()
    }
}

internal fun parseDriving(body: String): List<DriveEstimate> {
    val json = JSONObject(body)
    if (json.optString("status") != "1") return emptyList()
    val route = json.optJSONObject("route") ?: return emptyList()
    val paths = route.optJSONArray("paths") ?: return emptyList()
    fun cents(value: String) =
        value
            .toDoubleOrNull()
            ?.takeIf { it.isFinite() && it in .01..100000.0 }
            ?.let { (it * 100).roundToInt() }
    val candidates = ArrayList<DriveEstimate>(3)
    for (index in 0 until paths.length()) {
        val path = paths.optJSONObject(index) ?: continue
        val distance =
            path.optString("distance").toIntOrNull()?.takeIf { it in 1..2_000_000 } ?: continue
        val seconds =
            path.optString("duration").toIntOrNull()?.takeIf { it in 1..172800 } ?: continue
        val points = drivingPolyline(path) ?: continue
        val traced = points.zipWithNext().sumOf { (a, b) -> a.distanceTo(b) }
        if (traced !in distance * .65..distance * 1.45 || candidates.any { it.points == points })
            continue
        // v3 reports taxi_cost at route level. It is an estimate for the primary path
        // and cannot be reused as an independent price for the other alternatives.
        val fare =
            cents(path.optString("taxi_cost"))
                ?: if (index == 0) cents(route.optString("taxi_cost")) else null
        candidates += DriveEstimate(distance, seconds, fare, points, "高德方案 ${candidates.size + 1}")
        if (candidates.size == 3) break
    }
    return candidates
}

private fun drivingPolyline(path: JSONObject): List<GeoPoint>? {
    val steps = path.optJSONArray("steps") ?: return null
    val points = ArrayList<GeoPoint>()
    for (step in 0 until steps.length()) {
        val item = steps.optJSONObject(step) ?: return null
        val line = item.optString("polyline")
        if (line.isBlank()) {
            if (item.optString("distance").toIntOrNull() == 0) continue
            return null
        }
        for ((index, pair) in line.split(';').withIndex()) {
            val lon = pair.substringBefore(',').toDoubleOrNull() ?: return null
            val lat = pair.substringAfter(',', "").toDoubleOrNull() ?: return null
            if (lon !in -180.0..180.0 || lat !in -90.0..90.0) return null
            val point = GeoPoint(lon, lat).wgsFromAmap()
            val previous = points.lastOrNull()
            if (index == 0 && previous != null && previous.distanceTo(point) > 150) return null
            if (point != previous) points.add(point)
        }
    }
    return points.takeIf { it.size >= 2 }
}
