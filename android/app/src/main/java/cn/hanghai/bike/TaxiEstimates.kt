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
    private val fetch: (TaxiSegment, String) -> DriveEstimate? = ::fetchDriving,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private data class Entry(val at: Long, val estimate: DriveEstimate)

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
                        segment to estimate?.let { tariff.quote(segment, now, it) }
                    }
                }
                .awaitAll()
                .toMap()
        }
        return options.map { option ->
            quotes[option.taxi]?.let { option.copy(quote = it) } ?: option
        }
    }

    private suspend fun lookup(segment: TaxiSegment, refresh: Boolean): DriveEstimate? =
        permits.withPermit {
            val id = segment.pickup.point to segment.dropoff.point
            if (!refresh)
                synchronized(cache) { cache[id] }
                    ?.takeIf { clock() - it.at in 0 until 300_000L }
                    ?.let {
                        return@withPermit it.estimate
                    }
            val value =
                try {
                    runInterruptible(Dispatchers.IO) { fetch(segment, key) }
                } catch (_: IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                } catch (_: JSONException) {
                    null
                }
            if (value != null)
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
            "&extensions=all&output=json&key=" +
            URLEncoder.encode(key, "UTF-8")
    )
}

private fun fetchDriving(segment: TaxiSegment, key: String): DriveEstimate? {
    val connection = drivingUrl(segment, key).openConnection() as HttpsURLConnection
    return try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 3500
        connection.readTimeout = 4500
        connection.useCaches = false
        if (connection.responseCode != 200) return null
        val bytes = connection.inputStream.use { readStationBytes(it, 2 * 1024 * 1024) }
        parseDriving(bytes.toString(Charsets.UTF_8))
    } catch (_: IllegalArgumentException) {
        null // oversized or malformed response
    } finally {
        connection.disconnect()
    }
}

internal fun parseDriving(body: String): DriveEstimate? {
    val json = JSONObject(body)
    if (json.optString("status") != "1") return null
    val route = json.optJSONObject("route") ?: return null
    val path = route.optJSONArray("paths")?.optJSONObject(0) ?: return null
    val distance =
        path.optString("distance").toIntOrNull()?.takeIf { it in 1..2_000_000 } ?: return null
    val seconds =
        path.optString("duration").toIntOrNull()?.takeIf { it in 1..172800 } ?: return null
    val yuan =
        route.optString("taxi_cost").toDoubleOrNull()?.takeIf {
            it.isFinite() && it in .01..100000.0
        }
    return DriveEstimate(distance, seconds, yuan?.let { (it * 100).roundToInt() })
}
