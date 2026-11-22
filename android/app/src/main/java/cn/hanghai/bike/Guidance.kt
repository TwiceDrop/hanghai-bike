package cn.hanghai.bike

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max

data class Progress(val along: Double, val gap: Double, val remaining: Double)

data class Turn(val along: Double, val angle: Double) {
    val direction =
        when {
            abs(angle) >= 155 -> "掉头"
            angle < 0 -> "左转"
            else -> "右转"
        }
}

class Guidance(private val points: List<GeoPoint>) {
    private val distances = DoubleArray(points.size)
    val turns = mutableListOf<Turn>()

    init {
        for (i in 1 until points.size) distances[i] =
            distances[i - 1] + points[i].distanceTo(points[i - 1])
        var before = 0
        var after = 1
        for (i in 1 until points.lastIndex) {
            while (before + 1 < i && distances[i] - distances[before + 1] >= 14) before++
            after = max(after, i + 1)
            while (after < points.lastIndex && distances[after] - distances[i] < 14) after++
            if (distances[i] - distances[before] < 8 || distances[after] - distances[i] < 8)
                continue
            val angle =
                (bearing(points[i], points[after]) - bearing(points[before], points[i]) + 540) %
                    360 - 180
            if (abs(angle) < 40) continue
            val turn = Turn(distances[i], angle)
            val last = turns.lastOrNull()
            if (last == null || turn.along - last.along > 22) turns += turn
            else if (abs(angle) > abs(last.angle)) turns[turns.lastIndex] = turn
        }
    }

    private fun bearing(a: GeoPoint, b: GeoPoint) =
        Math.toDegrees(atan2((b.lon - a.lon) * METRES_PER_LON, (b.lat - a.lat) * METRES_PER_LAT))

    fun locate(fix: GeoPoint, previous: Double? = null): Progress {
        var along = 0.0
        var gap = fix.distanceTo(points.first())
        var best = Double.POSITIVE_INFINITY
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            val dx = (b.lon - a.lon) * METRES_PER_LON
            val dy = (b.lat - a.lat) * METRES_PER_LAT
            val fx = (fix.lon - a.lon) * METRES_PER_LON
            val fy = (fix.lat - a.lat) * METRES_PER_LAT
            val length = distances[i] - distances[i - 1]
            if (length == 0.0) continue
            val t = ((fx * dx + fy * dy) / (length * length)).coerceIn(0.0, 1.0)
            val offset = hypot(fx - t * dx, fy - t * dy)
            val pos = distances[i - 1] + length * t
            // Prefer continuity on overlapping roads, while allowing reacquisition after a detour.
            val score =
                offset +
                    if (previous == null) 0.0 else (abs(pos - previous) * 0.035).coerceAtMost(35.0)
            if (score < best) {
                best = score
                along = pos
                gap = offset
            }
        }
        return Progress(along, gap, distances.last() - along)
    }
}
