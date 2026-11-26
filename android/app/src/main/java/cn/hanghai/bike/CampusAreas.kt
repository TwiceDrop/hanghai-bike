package cn.hanghai.bike

import android.content.res.AssetManager
import java.io.DataInputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal fun ringsContain(rings: Array<IntArray>, x: Double, y: Double): Boolean {
    var inside = false
    for (ring in rings) {
        if (ring.isEmpty()) continue
        var ax = ring[ring.size - 2].toDouble()
        var ay = ring[ring.size - 1].toDouble()
        var i = 0
        while (i < ring.size) {
            val bx = ring[i].toDouble()
            val by = ring[i + 1].toDouble()
            val cross = (bx - ax) * (y - ay) - (by - ay) * (x - ax)
            if (
                kotlin.math.abs(cross) < 0.00001 &&
                    x >= min(ax, bx) &&
                    x <= max(ax, bx) &&
                    y >= min(ay, by) &&
                    y <= max(ay, by)
            )
                return false
            if ((ay > y) != (by > y) && (cross > 0) == (by > ay)) inside = !inside
            ax = bx
            ay = by
            i += 2
        }
    }
    return inside
}

internal fun segmentBlocksRings(rings: Array<IntArray>, ax: Int, ay: Int, bx: Int, by: Int): Boolean {
    if (ringsContain(rings, ax.toDouble(), ay.toDouble()) || ringsContain(rings, bx.toDouble(), by.toDouble()))
        return true
    val dx = (bx - ax).toDouble()
    val dy = (by - ay).toDouble()
    if (dx == 0.0 && dy == 0.0) return false
    var cutCount = 0
    var t0 = 0.0
    var t1 = 0.0
    var extraCuts: DoubleArray? = null
    for (ring in rings) {
        if (ring.isEmpty()) continue
        var pX = ring[ring.size - 2]
        var pY = ring[ring.size - 1]
        var i = 0
        while (i < ring.size) {
            val qX = ring[i]
            val qY = ring[i + 1]
            val ex = qX - pX
            val ey = qY - pY
            val den = dx * ey - dy * ex
            val px = (pX - ax).toDouble()
            val py = (pY - ay).toDouble()
            if (den != 0.0) {
                val t = (px * ey - py * ex) / den
                val u = (px * dy - py * dx) / den
                if (t > 0 && t < 1 && u >= 0 && u <= 1) {
                    when (cutCount) {
                        0 -> t0 = t
                        1 -> t1 = t
                        else -> {
                            var buf = extraCuts
                            if (buf == null) {
                                buf = DoubleArray(8)
                                buf[0] = 0.0
                                buf[1] = 1.0
                                buf[2] = t0
                                buf[3] = t1
                                extraCuts = buf
                            } else if (cutCount + 2 == buf.size) {
                                buf = buf.copyOf(buf.size * 2)
                                extraCuts = buf
                            }
                            buf[cutCount + 2] = t
                        }
                    }
                    cutCount++
                }
            }
            pX = qX
            pY = qY
            i += 2
        }
    }
    return when (cutCount) {
        0 -> ringsContain(rings, ax + 0.5 * dx, ay + 0.5 * dy)
        1 ->
            ringsContain(rings, ax + 0.5 * t0 * dx, ay + 0.5 * t0 * dy) ||
                ringsContain(rings, ax + 0.5 * (t0 + 1.0) * dx, ay + 0.5 * (t0 + 1.0) * dy)
        2 -> {
            val lo = min(t0, t1)
            val hi = max(t0, t1)
            (lo > 0.0 && ringsContain(rings, ax + 0.5 * lo * dx, ay + 0.5 * lo * dy)) ||
                (hi > lo && ringsContain(rings, ax + 0.5 * (lo + hi) * dx, ay + 0.5 * (lo + hi) * dy)) ||
                (hi < 1.0 && ringsContain(rings, ax + 0.5 * (hi + 1.0) * dx, ay + 0.5 * (hi + 1.0) * dy))
        }
        else -> {
            val buf = checkNotNull(extraCuts)
            val total = cutCount + 2
            java.util.Arrays.sort(buf, 0, total)
            for (i in 1 until total) {
                if (buf[i] == buf[i - 1]) continue
                val t = (buf[i] + buf[i - 1]) * 0.5
                if (ringsContain(rings, ax + t * dx, ay + t * dy)) return true
            }
            false
        }
    }
}

/** The graph excludes campus interiors. Apply the same boundary to off-graph station links. */
internal class CampusAreas(assets: AssetManager) {
    private companion object {
        const val CELL = 20_000
    }

    private class Area(
        val rings: Array<IntArray>,
        val west: Int,
        val east: Int,
        val south: Int,
        val north: Int,
    ) {
        fun contains(x: Double, y: Double): Boolean =
            x >= west && x <= east && y >= south && y <= north && ringsContain(rings, x, y)

        fun blocks(ax: Int, ay: Int, bx: Int, by: Int): Boolean {
            if (
                max(ax, bx) < west ||
                    min(ax, bx) > east ||
                    max(ay, by) < south ||
                    min(ay, by) > north
            )
                return false
            return segmentBlocksRings(rings, ax, ay, bx, by)
        }
    }

    private val areas =
        DataInputStream(assets.open("campuses.bin").buffered()).use { input ->
            require(input.readInt() == 0x48434131)
            List(input.readInt()) {
                val ringCount = input.readInt()
                var west = Int.MAX_VALUE
                var east = Int.MIN_VALUE
                var south = Int.MAX_VALUE
                var north = Int.MIN_VALUE
                val rings =
                    Array(ringCount) { ringIdx ->
                        val count = input.readInt()
                        IntArray(count * 2).also { coords ->
                            for (i in 0 until count) {
                                val x = input.readInt()
                                val y = input.readInt()
                                coords[i * 2] = x
                                coords[i * 2 + 1] = y
                                if (ringIdx == 0) {
                                    if (x < west) west = x
                                    if (x > east) east = x
                                    if (y < south) south = y
                                    if (y > north) north = y
                                }
                            }
                        }
                    }
                Area(rings, west, east, south, north)
            }
        }
    private val cells = mutableMapOf<Long, MutableList<Area>>()

    private fun key(x: Int, y: Int) = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)

    init {
        for (area in areas) {
            for (x in area.west / CELL..area.east / CELL) {
                for (y in area.south / CELL..area.north / CELL) {
                    cells.getOrPut(key(x, y)) { mutableListOf() }.add(area)
                }
            }
        }
    }

    fun contains(point: GeoPoint): Boolean {
        val px = (point.lon * 1e6).roundToInt()
        val py = (point.lat * 1e6).roundToInt()
        val bucket = cells[key(px / CELL, py / CELL)] ?: return false
        val dx = px.toDouble()
        val dy = py.toDouble()
        return bucket.any { it.contains(dx, dy) }
    }

    fun blocks(from: GeoPoint, to: GeoPoint): Boolean {
        val ax = (from.lon * 1e6).roundToInt()
        val ay = (from.lat * 1e6).roundToInt()
        val bx = (to.lon * 1e6).roundToInt()
        val by = (to.lat * 1e6).roundToInt()
        val west = min(ax, bx) / CELL
        val east = max(ax, bx) / CELL
        val south = min(ay, by) / CELL
        val north = max(ay, by) / CELL
        // A long estimated ride can cover more grid cells than there are polygons.
        if ((east - west + 1).toLong() * (north - south + 1) > areas.size)
            return areas.any { it.blocks(ax, ay, bx, by) }
        for (x in west..east) for (y in south..north) {
            val bucket = cells[key(x, y)] ?: continue
            if (bucket.any { it.blocks(ax, ay, bx, by) }) return true
        }
        return false
    }
}
