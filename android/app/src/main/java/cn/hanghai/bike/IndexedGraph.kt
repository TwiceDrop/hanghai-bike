package cn.hanghai.bike

import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.floor
import kotlin.math.sqrt

private const val DEG_TO_METRES_LON = METRES_PER_LON / 1e6
private const val DEG_TO_METRES_LAT = METRES_PER_LAT / 1e6

/** Sorted spatial cells, fixed-width vertices, then a contiguous adjacency list. */
internal class IndexedGraph(private val data: ByteBuffer, magic: Int) {
    private val tileCount = data.getInt(4)
    val nodeCount = data.getInt(8)
    private val nodes = 16 + tileCount * 12
    private val edges = nodes + (nodeCount + 1) * 12

    init {
        require(
            data.getInt(0) == magic &&
                edges.toLong() + data.getInt(12) * 4L == data.limit().toLong()
        )
    }

    fun point(id: Int): GeoPoint {
        val offset = nodes + id * 12
        return GeoPoint(data.getInt(offset) / 1e6, data.getInt(offset + 4) / 1e6)
    }

    fun distance(a: Int, b: Int): Double {
        val oa = nodes + a * 12
        val ob = nodes + b * 12
        val dx = (data.getInt(oa).toDouble() - data.getInt(ob)) * DEG_TO_METRES_LON
        val dy = (data.getInt(oa + 4).toDouble() - data.getInt(ob + 4)) * DEG_TO_METRES_LAT
        return sqrt(dx * dx + dy * dy)
    }

    fun distance(a: Int, b: GeoPoint): Double {
        val oa = nodes + a * 12
        val dx = (data.getInt(oa) / 1e6 - b.lon) * METRES_PER_LON
        val dy = (data.getInt(oa + 4) / 1e6 - b.lat) * METRES_PER_LAT
        return sqrt(dx * dx + dy * dy)
    }

    fun edgeStart(id: Int) = data.getInt(nodes + id * 12 + 8)

    fun edge(i: Int) = data.getInt(edges + i * 4)

    data class Candidate(val node: Int, val gap: Double)

    fun nearest(
        p: GeoPoint,
        radius: Double,
        count: Int,
        allowed: (GeoPoint) -> Boolean = { true },
    ): List<Candidate> {
        val x = floor(p.lon * 200).toInt()
        val y = floor(p.lat * 200).toInt()
        val radiusSq = radius * radius
        val hits = ArrayList<Candidate>()
        for (dx in -1..1) for (dy in -1..1) {
            val key = ((x + dx) shl 16) or (y + dy)
            var low = 0
            var high = tileCount
            while (low < high) {
                val middle = (low + high) ushr 1
                if (data.getInt(16 + middle * 12) < key) low = middle + 1 else high = middle
            }
            val offset = 16 + low * 12
            if (low == tileCount || data.getInt(offset) != key) continue
            val first = data.getInt(offset + 4)
            for (id in first until first + data.getInt(offset + 8)) {
                val nodeOffset = nodes + id * 12
                val dLon = (data.getInt(nodeOffset) / 1e6 - p.lon) * METRES_PER_LON
                val dLat = (data.getInt(nodeOffset + 4) / 1e6 - p.lat) * METRES_PER_LAT
                val d2 = dLon * dLon + dLat * dLat
                if (d2 <= radiusSq) hits.add(Candidate(id, sqrt(d2)))
            }
        }
        return hits
            .sortedBy(Candidate::gap)
            .asSequence()
            .filter { allowed(point(it.node)) }
            .take(count)
            .toList()
    }

    companion object {
        fun map(context: android.content.Context, name: String): ByteBuffer =
            FileInputStream(cachedAsset(context, name)).use { stream ->
                stream.channel.map(FileChannel.MapMode.READ_ONLY, 0, stream.channel.size())
            }
    }
}
