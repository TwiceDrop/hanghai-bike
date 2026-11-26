package cn.hanghai.bike

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.compose.runtime.Stable
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class MapPlace(
    val place: Place,
    val city: String,
    val category: String,
    val address: String,
    val priority: Int,
)

internal fun searchKey(text: String): String {
    // Unicode versions differ on which code points at the end of the CJK block are letters.
    if (
        text.isNotEmpty() &&
            text.all {
                it in 'a'..'z' || it in '0'..'9' || (it in '\u4e00'..'\u9fff' && it.isLetter())
            }
    )
        return text
    return Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT).filter {
        it.isLetterOrDigit()
    }
}

private val cityPrefixes = listOf("杭州市", "海宁市", "杭州", "海宁")

internal fun citySearchTerm(query: String, region: String?): Pair<String, String>? {
    val prefix =
        cityPrefixes.firstOrNull { query.length > it.length && query.startsWith(it) } ?: return null
    val city = prefix.take(2)
    return if (region == null || region == city) city to query.removePrefix(prefix) else null
}

internal fun isStationNumberQuery(query: String): Boolean =
    query.length >= 3 && query.all(Char::isDigit)

/** One insertion, deletion, substitution or adjacent transposition in a name fragment. */
internal fun nearName(
    query: String,
    value: String,
    start: Int = 0,
    end: Int = value.length,
): Boolean {
    val length = end - start
    val minLength = query.length - 1
    if (query.length < 2 || length < minLength) return false
    for (offset in start..end - minLength) {
        var i = 0
        while (i < query.length && offset + i < end && query[i] == value[offset + i]) i++
        if (i == query.length) return true
        fun tail(skipQ: Int, skipV: Int): Boolean {
            val tailLen = query.length - i - skipQ
            return offset + i + skipV + tailLen <= end &&
                value.regionMatches(offset + i + skipV, query, i + skipQ, tailLen)
        }
        if (tail(1, 1) || (query.length > 2 && tail(1, 0)) || tail(0, 1)) return true
        if (
            i + 1 < query.length &&
                offset + i + 1 < end &&
                query[i] == value[offset + i + 1] &&
                query[i + 1] == value[offset + i] &&
                tail(2, 2)
        )
            return true
    }
    return false
}

private inline fun anyDelimitedToken(
    delimited: String,
    predicate: (start: Int, end: Int) -> Boolean,
): Boolean {
    var start = 0
    while (true) {
        val sep = delimited.indexOf('|', start)
        val end = if (sep < 0) delimited.length else sep
        if (predicate(start, end)) return true
        if (sep < 0) return false
        start = sep + 1
    }
}

internal fun hasExactToken(delimited: String, token: String): Boolean =
    anyDelimitedToken(delimited) { s, e ->
        e - s == token.length && delimited.regionMatches(s, token, 0, token.length)
    }

internal fun hasPrefixToken(delimited: String, prefix: String): Boolean =
    anyDelimitedToken(delimited) { s, e ->
        e - s >= prefix.length && delimited.regionMatches(s, prefix, 0, prefix.length)
    }

internal fun hasNearToken(delimited: String, query: String): Boolean =
    anyDelimitedToken(delimited) { s, e -> nearName(query, delimited, s, e) }

private fun oneEdit(a: String, b: String): Boolean {
    if (abs(a.length - b.length) > 1) return false
    val i = (0 until minOf(a.length, b.length)).firstOrNull { a[it] != b[it] } ?: return true
    return when {
        a.length < b.length -> a.regionMatches(i, b, i + 1, a.length - i)
        a.length > b.length -> a.regionMatches(i + 1, b, i, a.length - i - 1)
        a.regionMatches(i + 1, b, i + 1, a.length - i - 1) -> true
        else ->
            i + 1 < a.length &&
                a[i] == b[i + 1] &&
                a[i + 1] == b[i] &&
                a.regionMatches(i + 2, b, i + 2, a.length - i - 2)
    }
}

/** Posting lists contain sorted, dense SQLite row ids. Rank by votes, then id for ties. */
internal fun addFuzzyCandidates(ids: MutableSet<Int>, lists: List<IntArray>, minVotes: Int) {
    val first = lists.mapNotNull { it.firstOrNull() }.minOrNull() ?: return
    val last = lists.maxOf { it.lastOrNull() ?: first }
    val counts = IntArray(last - first + 1)
    val histogram = IntArray(lists.size + 1)
    for (list in lists) for (id in list) {
        val score = ++counts[id - first]
        if (score > 1) histogram[score - 1]--
        histogram[score]++
    }
    var quota = 2400
    var threshold = lists.size
    while (threshold > minVotes && histogram[threshold] < quota) {
        quota -= histogram[threshold]
        threshold--
    }
    for (i in counts.indices) {
        val score = counts[i]
        if (score == threshold && quota > 0) {
            ids.add(first + i)
            quota--
        } else if (score > threshold) ids.add(first + i)
    }
}

internal const val PLACE_COLUMNS =
    "p.id,p.source,p.name,p.city,p.category,p.address,p.lon,p.lat,p.priority"

internal fun labelsQuery(city: String?): String {
    val cityCondition = if (city == null) "" else " AND p.city=?"
    return "SELECT $PLACE_COLUMNS FROM places p WHERE lon BETWEEN ? AND ? AND lat BETWEEN ? AND ?$cityCondition ORDER BY priority DESC,id LIMIT ?"
}

internal fun nearestPlaceQuery(): String =
    "SELECT $PLACE_COLUMNS FROM places p WHERE lon BETWEEN ? AND ? AND lat BETWEEN ? AND ?"

internal fun tileRange(low: Double, high: Double): IntRange =
    floor(low * 40).toInt()..floor(high * 40).toInt()

internal fun buildLatinQuery(q: String, spell: (Char) -> String?): String =
    buildString(q.length * 4) {
        for (i in q.indices) {
            val ch = q[i]
            val mapped = spell(ch)
            if (mapped != null) append(mapped) else append(ch)
        }
    }

@Stable
class CityMap private constructor(private val db: SQLiteDatabase) {
    private val placeColumns = PLACE_COLUMNS
    private val searchColumns = "$placeColumns,p.aliases,p.roman"
    private val postingsCache =
        object : android.util.LruCache<String, IntArray>(262_144) {
            override fun sizeOf(key: String, value: IntArray): Int = value.size.coerceAtLeast(1)
        }

    private fun place(c: Cursor) =
        MapPlace(
            Place(
                GeoPoint(c.getDouble(6), c.getDouble(7)),
                c.getString(2),
                c.getString(1).takeIf { it.startsWith("hz:") || it.startsWith("hn:") },
            ),
            c.getString(3),
            c.getString(4),
            c.getString(5),
            c.getInt(8),
        )

    private val syllables by lazy {
        buildMap {
            db.rawQuery("SELECT ch,spelling FROM syllables", null).use { c ->
                while (c.moveToNext()) put(c.getString(0).single(), c.getString(1))
            }
        }
    }

    private fun postings(token: String): IntArray {
        postingsCache.get(token)?.let { return it }
        val decoded =
            db.rawQuery("SELECT postings FROM words WHERE gram=?", arrayOf(token)).use { c ->
                if (!c.moveToFirst()) return@use IntArray(0)
                val bytes = c.getBlob(0)
                val ids = IntArray(bytes.count { it >= 0 })
                var last = 0
                var delta = 0
                var shift = 0
                var i = 0
                for (byte in bytes) {
                    val v = byte.toInt() and 255
                    delta = delta or ((v and 127) shl shift)
                    if (v < 128) {
                        last += delta
                        ids[i++] = last
                        delta = 0
                        shift = 0
                    } else shift += 7
                }
                ids
            }
        if (decoded.size <= 131_072) postingsCache.put(token, decoded)
        return decoded
    }

    suspend fun search(input: String, around: GeoPoint?, filter: String): List<MapPlace> {
        val original = searchKey(input).take(64)
        val region = filter.takeUnless { it == "全部" }
        if (original.isEmpty() && around == null) return emptyList()
        if (original.isEmpty() && around != null)
            return labels(
                    GeoBounds(around.lon - .12, around.lat - .1, around.lon + .12, around.lat + .1),
                    100,
                    region,
                )
                .sortedBy { it.place.point.distanceTo(around) }
                .take(30)

        data class Hit(val value: MapPlace, val score: Int, val distance: Double)
        val hits = HashMap<Int, Hit>()
        val index = HashMap<String, IntArray>()
        fun lookup(key: String) = index.getOrPut(key) { postings(key) }
        val nearby by lazy {
            if (around == null) return@lazy emptyList<Int>()
            val local = mutableListOf<Int>()
            db.rawQuery(
                    "SELECT id FROM places WHERE lon BETWEEN ? AND ? AND lat BETWEEN ? AND ? ORDER BY (lon-?)*(lon-?)+(lat-?)*(lat-?) LIMIT 600",
                    arrayOf(
                        (around.lon - .025).toString(),
                        (around.lon + .025).toString(),
                        (around.lat - .025).toString(),
                        (around.lat + .025).toString(),
                        around.lon.toString(),
                        around.lon.toString(),
                        around.lat.toString(),
                        around.lat.toString(),
                    ),
                )
                .use { c -> while (c.moveToNext()) local += c.getInt(0) }
            local
        }
        suspend fun pass(q: String, regionName: String?, penalty: Int, fuzzy: Boolean) {
            val context = currentCoroutineContext()
            val latinQuery = buildLatinQuery(q, syllables::get)
            val ids = LinkedHashSet<Int>()
            val queryForms = listOf(q, latinQuery).distinct()
            for (term in queryForms) {
                context.ensureActive()
                if (term != q && q.length <= 2 && ids.size >= 128) continue
                if (!fuzzy && term.length <= 2 && lookup(term).size > 3000) {
                    val sql =
                        "SELECT id FROM short_prefix WHERE gram=?" +
                            if (regionName == null) "" else " AND city=?"
                    db.rawQuery(sql, listOfNotNull(term, regionName).toTypedArray()).use { c ->
                        while (c.moveToNext()) ids += c.getInt(0)
                    }
                    val all = lookup(term)
                    for (id in nearby) if (all.binarySearch(id) >= 0) ids += id
                    // Include non-prefix matches when the typed fragment is frequent.
                    for (i in all.indices step (all.size / 600).coerceAtLeast(1)) ids += all[i]
                    continue
                }
                val grams = (if (term.length <= 1) listOf(term) else term.windowed(2)).distinct()
                if (!fuzzy) {
                    val lists = grams.map(::lookup).sortedBy { it.size }
                    val first = lists.firstOrNull() ?: continue
                    val rest = lists.drop(1)
                    for (i in first.indices) {
                        if (i % 512 == 0) context.ensureActive()
                        val id = first[i]
                        if (rest.all { it.binarySearch(id) >= 0 }) ids += id
                    }
                } else {
                    val tokens =
                        if (term.length <= 3) term.map { it.toString() }.distinct() else grams
                    val lists = tokens.map(::lookup)
                    val minVotes = (tokens.size - 3).coerceAtLeast(1)
                    addFuzzyCandidates(ids, lists, minVotes)
                }
            }
            val cityCondition = if (regionName == null) "" else " AND p.city=?"
            val args = listOfNotNull(regionName).toTypedArray()
            for (batch in ids.chunked(350)) {
                context.ensureActive()
                val sql =
                    "SELECT $searchColumns FROM places p WHERE p.id IN (${batch.joinToString(",")})$cityCondition"
                db.rawQuery(sql, args).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getInt(0)
                        val aliases = c.getString(9)
                        val latin = c.getString(10)
                        val name = searchKey(c.getString(2))
                        val score =
                            penalty +
                                when {
                                    q == name -> 0
                                    hasExactToken(aliases, q) -> 1
                                    hasExactToken(latin, latinQuery) -> 2
                                    name.startsWith(q) -> 3
                                    hasPrefixToken(aliases, q) -> 4
                                    hasPrefixToken(latin, latinQuery) -> 5
                                    q.isNotEmpty() && q in aliases -> 6
                                    latinQuery.isNotEmpty() && latinQuery in latin -> 7
                                    fuzzy && q.length == name.length && oneEdit(q, name) -> 8
                                    fuzzy && oneEdit(q, name) -> 9
                                    fuzzy &&
                                        (hasNearToken(aliases, q) ||
                                            hasNearToken(latin, latinQuery)) -> 10
                                    else -> continue
                                }
                        if (score < (hits[id]?.score ?: Int.MAX_VALUE)) {
                            val value = place(c)
                            hits[id] =
                                Hit(value, score, around?.let(value.place.point::distanceTo) ?: 0.0)
                        }
                    }
                }
            }
        }
        pass(original, region, 0, false)
        val local = citySearchTerm(original, region)
        local?.let { (city, term) -> pass(term, city, 2, false) }
        if (hits.size < 10 && original.length >= 2 && !original.all(Char::isDigit)) {
            pass(original, region, 0, true)
            local?.let { (city, term) ->
                if (term.length >= 2 && !term.all(Char::isDigit)) pass(term, city, 2, true)
            }
        }
        val exactStationNumber =
            isStationNumberQuery(original) &&
                hits.values.any { it.score <= 1 && it.value.place.stationId != null }
        val result = mutableListOf<MapPlace>()
        for (hit in
            hits.values.sortedWith(
                compareBy<Hit> { it.score }
                    .thenByDescending { it.value.priority }
                    .thenBy { it.distance }
                    .thenBy { it.value.place.name.length }
            )) {
            if (exactStationNumber && (hit.value.place.stationId == null || hit.score > 1)) continue
            if (
                result.none {
                    it.place.name == hit.value.place.name &&
                        it.place.point.distanceTo(hit.value.place.point) < 55
                }
            )
                result += hit.value
            if (result.size >= 60) break
        }
        return result
    }

    fun labels(b: GeoBounds, limit: Int, city: String? = null): List<MapPlace> {
        val result = mutableListOf<MapPlace>()
        val args =
            listOfNotNull(
                b.west.toString(),
                b.east.toString(),
                b.south.toString(),
                b.north.toString(),
                city,
                limit.toString(),
            ).toTypedArray()
        db.rawQuery(labelsQuery(city), args)
            .use { c -> while (c.moveToNext()) result += place(c) }
        return result
    }

    fun nameAt(p: GeoPoint): String? {
        val b = GeoBounds(p.lon - .0004, p.lat - .0004, p.lon + .0004, p.lat + .0004)
        var bestName: String? = null
        var bestDistance = 30.0
        var bestPriority = Int.MIN_VALUE
        var bestId = Int.MAX_VALUE
        db.rawQuery(
                nearestPlaceQuery(),
                arrayOf(
                    b.west.toString(),
                    b.east.toString(),
                    b.south.toString(),
                    b.north.toString(),
                ),
            )
            .use { c ->
                while (c.moveToNext()) {
                    val distance = GeoPoint(c.getDouble(6), c.getDouble(7)).distanceTo(p)
                    val priority = c.getInt(8)
                    val id = c.getInt(0)
                    // Preserve the previous priority and ID order for points at the same distance.
                    if (distance < bestDistance ||
                        (distance == bestDistance && bestName != null &&
                            (priority > bestPriority || (priority == bestPriority && id < bestId)))
                    ) {
                        bestDistance = distance
                        bestPriority = priority
                        bestId = id
                        bestName = c.getString(2)
                    }
                }
            }
        return bestName
    }

    fun geometry(b: GeoBounds, detail: Int, draw: (Int, ByteArray) -> Unit) {
        val columns = tileRange(b.west, b.east).joinToString(",")
        val rows = tileRange(b.south, b.north).joinToString(",")
        val geom = if (detail <= 2) "coalesce(f.coarse,f.geom)" else "f.geom"
        db.rawQuery(
                "SELECT f.kind,$geom FROM features f WHERE f.rowid IN (SELECT id FROM tiles WHERE x IN ($columns) AND y IN ($rows) AND detail<=?) AND f.west<=? AND f.east>=? AND f.south<=? AND f.north>=?",
                arrayOf(
                    detail.toString(),
                    b.east.toString(),
                    b.west.toString(),
                    b.north.toString(),
                    b.south.toString(),
                ),
            )
            .use { c ->
                while (c.moveToNext()) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    draw(c.getInt(0), c.getBlob(1))
                }
            }
    }

    companion object {
        @Synchronized
        fun open(context: Context): CityMap {
            val file = cachedAsset(context, "cities.sqlite")
            return CityMap(
                SQLiteDatabase.openDatabase(
                    file.path,
                    null,
                    SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                )
            )
        }
    }
}
