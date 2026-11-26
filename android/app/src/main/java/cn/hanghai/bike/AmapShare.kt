package cn.hanghai.bike

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener

internal sealed interface AmapShare {
    data class Pin(val place: Place) : AmapShare

    data class Route(val start: Place?, val end: Place?) : AmapShare
}

private fun params(uri: Uri) =
    uri.queryParameterNames.associate { it.lowercase() to uri.getQueryParameter(it).orEmpty() }

private fun routeEnd(p: Map<String, String>, start: Boolean): Place? {
    val key = if (start) "from" else "to"
    val other = if (start) "start" else "dest"
    val short = if (start) "s" else "d"
    val fields = (p["$key[lnglat]"] ?: p["$key[location]"] ?: p[key] ?: p[other])?.split(',')
    val name = p["$key[name]"] ?: p["${short}name"] ?: p["${other}name"] ?: fields?.getOrNull(2)
    val lon = p["${short}lon"] ?: p["${short}lng"] ?: p["$key[lon]"] ?: fields?.getOrNull(0)
    val lat = p["${short}lat"] ?: p["$key[lat]"] ?: fields?.getOrNull(1)
    return pointPlace(lon, lat, p["coordinate"] != "wgs84" && p["dev"] != "1", name)
}

private fun routeId(p: Map<String, String>, start: Boolean): String? {
    val key = if (start) "from" else "to"
    return listOf(
            p["$key[id]"],
            p[if (start) "sid" else "did"],
            p[if (start) "startid" else "destid"],
        )
        .filterNotNull()
        .firstOrNull { poiId.matches(it) }
}

private fun Uri.isAmapDeepLink() =
    !host.isNullOrEmpty() && scheme?.lowercase(Locale.ROOT) in setOf("androidamap", "amapuri")

private fun parseShareUri(
    uri: Uri,
    label: String?,
    fetch: ((Uri) -> SharePage)? = null,
): AmapShare? {
    val deep = uri.isAmapDeepLink()
    if (!deep && !trusted(uri)) return null
    val p = params(uri)
    val locatedStart = routeEnd(p, true)
    val locatedEnd = routeEnd(p, false)
    val sid = if (locatedStart == null) routeId(p, true) else null
    val did = if (locatedEnd == null) routeId(p, false) else null
    if ((sid != null || did != null) && fetch == null) return null
    val start = locatedStart ?: sid?.let { fetchPoi(it, p["from[name]"], fetch!!) }
    val end = locatedEnd ?: did?.let { fetchPoi(it, p["to[name]"], fetch!!) }
    if (start != null || end != null) return AmapShare.Route(start, end)
    if (deep) {
        if (uri.host?.lowercase(Locale.ROOT) !in setOf("viewmap", "poi", "show", "map")) return null
        return pointPlace(
                p["lon"] ?: p["lng"],
                p["lat"],
                p["dev"] != "1",
                p["poiname"] ?: p["name"] ?: label,
            )
            ?.let(AmapShare::Pin)
    }
    return parsePin(uri, label)?.let(AmapShare::Pin)
}

internal fun localAmapShare(text: String): AmapShare? {
    val uri = mapShareLink(text)
    if (uri != null)
        return shareUris(uri).firstNotNullOfOrNull { parseShareUri(it, sharedName(text)) }
    val direct = Uri.parse(text.trim())
    if (direct.isAmapDeepLink()) return parseShareUri(direct, sharedName(text))
    return parseMapPlace(text)?.let(AmapShare::Pin)
}

private val poiId = Regex("""B[0-9A-Z]{7,14}""", RegexOption.IGNORE_CASE)

private fun poiId(uri: Uri): String? {
    val p = params(uri)
    val inPath =
        uri.pathSegments
            .zipWithNext()
            .firstOrNull { it.first in setOf("place", "poi", "detail") }
            ?.second
    return listOf(inPath, p["poiid"], p["poi_id"], p["id"], p["p"]?.substringBefore(','))
        .filterNotNull()
        .firstOrNull { poiId.matches(it) }
}

internal fun detailPlace(json: String, expectedId: String, label: String?): Place? {
    val data = runCatching { JSONObject(json).optJSONObject("data") }.getOrNull() ?: return null
    val base = data.optJSONObject("base") ?: data
    val id = base.optString("poiid").ifBlank { base.optString("id") }
    if (id.isNotBlank() && !id.equals(expectedId, true)) return null
    val name = base.optString("name").ifBlank { label }
    val pair = base.optString("location").split(',')
    return pointPlace(
        base.optString("x").ifBlank { pair.getOrNull(0) },
        base.optString("y").ifBlank { pair.getOrNull(1) },
        true,
        name,
    )
}

// Mobile share pages can carry the actual map URI in a query value or a hash router.
private fun shareUris(uri: Uri): List<Uri> = buildList {
    add(uri)
    val fragmentQuery = uri.encodedFragment?.substringAfter('?', "")
    if (!fragmentQuery.isNullOrBlank())
        add(uri.buildUpon().fragment(null).encodedQuery(fragmentQuery).build())
    val query = params(uri)
    for (key in listOf("url", "schema", "scheme", "target", "jumpurl", "link")) {
        val nested = query[key] ?: continue
        val target = Uri.parse(nested).upgradeHttp()
        if (trusted(target) || target.isAmapDeepLink()) add(target)
    }
}

private fun fetchPoi(id: String, name: String?, fetch: (Uri) -> SharePage): Place? {
    val details =
        Uri.parse("https://www.amap.com/detail/get/detail")
            .buildUpon()
            .appendQueryParameter("id", id)
            .build()
    return detailPlace(fetch(details).body, id, name)
}

private val schemaScript =
    Regex(
        """<script\b[^>]*application/ld\+json[^>]*>(.*?)</script>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

private fun schemaPlace(html: String): Place? {
    for (match in schemaScript.findAll(html).take(8)) {
        val obj =
            runCatching { JSONTokener(match.groupValues[1]).nextValue() as? JSONObject }.getOrNull()
                ?: continue
        val geo = obj.optJSONObject("geo") ?: continue
        pointPlace(
                geo.optString("longitude"),
                geo.optString("latitude"),
                true,
                obj.optString("name"),
            )
            ?.let {
                return it
            }
    }
    return null
}

private val embedded =
    Regex("""(?:https?://|androidamap://|amapuri://)[^\s"'<>\\]+""", RegexOption.IGNORE_CASE)
private val pageRedirect =
    Regex(
        """(?:location(?:\.href)?\s*=\s*|location\.(?:replace|assign)\(\s*|\burl\s*=\s*)["']?((?:https?://|//|/)[^"'<>\s)]+)""",
        RegexOption.IGNORE_CASE,
    )

private fun officialUrl(base: Uri, next: String): Uri? {
    val resolved =
        runCatching { Uri.parse(URL(URL(base.toString()), next).toString()) }.getOrNull()
            ?: return null
    return resolved.upgradeHttp().takeIf(::trusted)
}

internal data class SharePage(val redirect: String? = null, val body: String = "")

private fun readPage(uri: Uri, onOpen: ((HttpURLConnection) -> Unit)? = null): SharePage {
    val connection = URL(uri.toString()).openConnection() as HttpURLConnection
    try {
        onOpen?.invoke(connection)
        connection.connectTimeout = 4500
        connection.readTimeout = 5000
        connection.instanceFollowRedirects = false
        if (uri.host == "www.amap.com" && uri.path == "/detail/get/detail")
            connection.setRequestProperty("Referer", "https://www.amap.com/")
        connection.setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36",
        )
        if (connection.responseCode in 300..399)
            return SharePage(redirect = connection.getHeaderField("Location"))
        if (connection.responseCode == 404 || connection.responseCode == 410) return SharePage()
        if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
        val charsetName =
            connection.contentType
                .orEmpty()
                .split(';')
                .drop(1)
                .map { it.trim().split('=', limit = 2) }
                .firstOrNull { it.size == 2 && it[0].trim().equals("charset", ignoreCase = true) }
                ?.get(1)
                ?.trim()
                ?.trim('"')
        val encoding =
            charsetName?.let {
                try {
                    charset(it)
                } catch (_: IllegalArgumentException) {
                    null
                }
            } ?: Charsets.UTF_8
        val body =
            connection.inputStream.bufferedReader(encoding).use { reader ->
                val buffer = CharArray(4096)
                buildString {
                    while (length < 512_000) {
                        if (Thread.currentThread().isInterrupted) {
                            throw InterruptedIOException("Interrupted")
                        }
                        val n = reader.read(buffer, 0, minOf(buffer.size, 512_000 - length))
                        if (n < 0) break
                        append(buffer, 0, n)
                    }
                }
            }
        return SharePage(body = body)
    } finally {
        connection.disconnect()
    }
}

internal suspend fun resolveAmapShareAsync(text: String): AmapShare? =
    withContext(Dispatchers.IO) {
        val active = AtomicReference<HttpURLConnection?>()
        val worker =
            async {
                runInterruptible {
                    resolveAmapShare(text) { uri ->
                        if (!isActive) throw InterruptedIOException("Cancelled")
                        readPage(uri) { connection ->
                            active.set(connection)
                            if (!isActive) throw InterruptedIOException("Cancelled")
                        }
                    }
                }
            }
        try {
            worker.await()
        } finally {
            worker.cancel()
            active.getAndSet(null)?.disconnect()
        }
    }

internal fun resolveAmapShare(text: String, fetch: (Uri) -> SharePage = ::readPage): AmapShare? {
    localAmapShare(text)?.let {
        return it
    }
    var uri = mapShareLink(text) ?: return null
    val label = sharedName(text)
    val visited = mutableSetOf<Uri>()
    var id: String? = null
    for (hop in 0 until 6) {
        if (!visited.add(uri) || Thread.currentThread().isInterrupted) break
        for (candidate in shareUris(uri)) {
            parseShareUri(candidate, label, fetch)?.let {
                return it
            }
            id = poiId(candidate) ?: id
        }
        val page =
            try {
                fetch(uri)
            } catch (e: IOException) {
                if (id == null || Thread.currentThread().isInterrupted) throw e
                break
            }
        val html =
            page.body
                .replace("&amp;", "&")
                .replace("&#38;", "&")
                .replace("\\/", "/")
                .replace("\\u0026", "&", true)
        if (page.redirect == null) {
            schemaPlace(html)?.let {
                return AmapShare.Pin(it)
            }
            val found = embedded.findAll(html).take(90).map { Uri.parse(it.value).upgradeHttp() }
            for (link in found) {
                val linkedId = if (trusted(link) || link.isAmapDeepLink()) poiId(link) else null
                if (id != null && linkedId != null && !id.equals(linkedId, true)) continue
                parseShareUri(link, label, fetch)?.let {
                    return it
                }
                id = id ?: linkedId
            }
        }
        val next = page.redirect ?: pageRedirect.find(html)?.groupValues?.get(1) ?: break
        val candidate = Uri.parse(next)
        if (candidate.isAmapDeepLink()) {
            parseShareUri(candidate, label, fetch)?.let {
                return it
            }
            break
        }
        uri = officialUrl(uri, next) ?: break
    }
    val poi = id ?: return null
    return fetchPoi(poi, label, fetch)?.let(AmapShare::Pin)
}

internal fun openAmapPicker(context: Context): Boolean {
    val intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("androidamap://rootmap?sourceApplication=杭海骑行"))
            .setPackage("com.autonavi.minimap")
    return try {
        context.startActivity(intent)
        true
    } catch (_: android.content.ActivityNotFoundException) {
        val launch =
            context.packageManager.getLaunchIntentForPackage("com.autonavi.minimap") ?: return false
        try {
            context.startActivity(launch)
            true
        } catch (_: RuntimeException) {
            false
        }
    } catch (_: SecurityException) {
        false
    }
}
