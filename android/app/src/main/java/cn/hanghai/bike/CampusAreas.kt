package cn.hanghai.bike

import android.content.res.AssetManager
import java.io.DataInputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The graph excludes campus interiors. Apply the same boundary to off-graph station links. */
internal class CampusAreas(assets: AssetManager) {
    private companion object {
        const val CELL = 20_000
    }

    private class Area(val rings: List<List<Point>>) {
        val west = rings.first().minOf { it.x }
        val east = rings.first().maxOf { it.x }
        val south = rings.first().minOf { it.y }
        val north = rings.first().maxOf { it.y }

        fun contains(x: Double, y: Double): Boolean {
            if (x < west || x > east || y < south || y > north) return false
            var inside = false
            for (ring in rings) {
                var a = ring.last()
                for (b in ring) {
                    val cross = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
                    if (
                        kotlin.math.abs(cross) < 0.00001 &&
                            x >= min(a.x, b.x) &&
                            x <= max(a.x, b.x) &&
                            y >= min(a.y, b.y) &&
                            y <= max(a.y, b.y)
                    )
                        return false
                    if ((a.y > y) != (b.y > y) && (cross > 0) == (b.y > a.y)) inside = !inside
                    a = b
                }
            }
            return inside
        }

        fun blocks(a: Point, b: Point): Boolean {
            if (
                max(a.x, b.x) < west ||
                    min(a.x, b.x) > east ||
                    max(a.y, b.y) < south ||
                    min(a.y, b.y) > north
            )
                return false
            if (
                contains(a.x.toDouble(), a.y.toDouble()) || contains(b.x.toDouble(), b.y.toDouble())
            )
                return true
            val dx = (b.x - a.x).toDouble()
            val dy = (b.y - a.y).toDouble()
            if (dx == 0.0 && dy == 0.0) return false
            val cuts = mutableListOf(0.0, 1.0)
            for (ring in rings) {
                var p = ring.last()
                for (q in ring) {
                    val ex = q.x - p.x
                    val ey = q.y - p.y
                    val den = dx * ey - dy * ex
                    val px = (p.x - a.x).toDouble()
                    val py = (p.y - a.y).toDouble()
                    if (den != 0.0) {
                        val t = (px * ey - py * ex) / den
                        val u = (px * dy - py * dx) / den
                        if (t > 0 && t < 1 && u >= 0 && u <= 1) cuts.add(t)
                    }
                    p = q
                }
            }
            cuts.sort()
            for (i in 1 until cuts.size) {
                if (cuts[i] == cuts[i - 1]) continue
                val t = (cuts[i] + cuts[i - 1]) * 0.5
                if (contains(a.x + t * dx, a.y + t * dy)) return true
            }
            return false
        }
    }

    private data class Point(val x: Int, val y: Int) {
        constructor(p: GeoPoint) : this((p.lon * 1e6).roundToInt(), (p.lat * 1e6).roundToInt())
    }

    private val areas =
        DataInputStream(assets.open("campuses.bin").buffered()).use { input ->
            require(input.readInt() == 0x48434131)
            List(input.readInt()) {
                Area(
                    List(input.readInt()) {
                        List(input.readInt()) { Point(input.readInt(), input.readInt()) }
                    }
                )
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
        val p = Point(point)
        return cells[key(p.x / CELL, p.y / CELL)].orEmpty().any {
            it.contains(p.x.toDouble(), p.y.toDouble())
        }
    }

    fun blocks(from: GeoPoint, to: GeoPoint): Boolean {
        val a = Point(from)
        val b = Point(to)
        val west = min(a.x, b.x) / CELL
        val east = max(a.x, b.x) / CELL
        val south = min(a.y, b.y) / CELL
        val north = max(a.y, b.y) / CELL
        // A long estimated ride can cover more grid cells than there are polygons.
        if ((east - west + 1).toLong() * (north - south + 1) > areas.size)
            return areas.any { it.blocks(a, b) }
        for (x in west..east) for (y in south..north) {
            if (cells[key(x, y)].orEmpty().any { it.blocks(a, b) }) return true
        }
        return false
    }
}
