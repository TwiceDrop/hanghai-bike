package cn.hanghai.bike

import kotlin.math.abs

internal const val BIKE_METRES_PER_MINUTE = 235.0
private const val TARGET = 48 * BIKE_METRES_PER_MINUTE
private const val LIMIT = 55 * BIKE_METRES_PER_MINUTE

internal fun RidePath.planningMetres() = metres * if (straightLine) 1.35 else 1.0

internal fun RidePath.needsRenewal() = planningMetres() > LIMIT

/** Split on the actual route. Both directions of the side trip must be rideable. */
internal class RentalStops(catalog: Catalog, private val bikes: Planner) {
    private val byCity = catalog.stations.filterNot(Station::inactive).groupBy(Station::city)

    private data class Candidate(val station: Station, val index: Int, val cost: Double)

    fun split(leg: JourneyLeg): List<JourneyLeg> {
        if (!leg.path.needsRenewal()) return listOf(leg)
        val remaining = ArrayDeque<JourneyLeg>()
        val result = mutableListOf<JourneyLeg>()
        val used = mutableSetOf(leg.from.stationId, leg.to.stationId)
        remaining.add(leg)
        while (remaining.isNotEmpty()) {
            val current = remaining.removeFirst()
            val parts = if (current.path.needsRenewal()) cut(current, used) else null
            if (parts == null) {
                result.add(current)
            } else {
                used.add(parts.first.to.stationId)
                remaining.addFirst(parts.second)
                remaining.addFirst(parts.first)
            }
        }
        return result
    }

    private fun cut(leg: JourneyLeg, used: Set<String?>): Pair<JourneyLeg, JourneyLeg>? {
        val route = leg.path
        val shape = route.points
        val candidates = mutableListOf<Candidate>()
        val stations = byCity[leg.city].orEmpty()
        var distance = 0.0
        var lastSample = -1000.0
        fun sample(point: GeoPoint, at: Double, index: Int) {
            if (at < 2200 || at > LIMIT || at - lastSample < 320) return
            lastSample = at
            for (s in stations) {
                val gap = s.point.distanceTo(point)
                if (gap <= 1250 && s.id !in used && at + gap < LIMIT)
                    candidates.add(Candidate(s, index, gap * 3 + abs(TARGET - at)))
            }
        }
        if (route.straightLine) {
            val from = leg.from.point
            val to = leg.to.point
            val estimated = route.planningMetres()
            for (at in 2400..LIMIT.toInt() step 400) {
                val fraction = at / estimated
                sample(
                    GeoPoint(
                        from.lon + (to.lon - from.lon) * fraction,
                        from.lat + (to.lat - from.lat) * fraction,
                    ),
                    at.toDouble(),
                    0,
                )
            }
        } else {
            for (i in 1 until shape.lastIndex) {
                distance += shape[i - 1].distanceTo(shape[i])
                if (distance > LIMIT) break
                sample(shape[i], distance, i)
            }
        }
        for (c in candidates.sortedBy { it.cost }.distinctBy { it.station.id }.take(10)) {
            val via = c.station.asPlace()
            val first: RidePath
            val second: RidePath
            if (route.straightLine) {
                first = bikes.between(leg.from.point, via.point)
                if (first.planningMetres() > LIMIT) continue
                second = bikes.between(via.point, leg.to.point)
                if (second.planningMetres() >= route.planningMetres() - 1000) continue
            } else {
                val pivot = shape[c.index]
                val incoming = bikes.connector(pivot, via.point) ?: continue
                val outgoing = bikes.connector(via.point, pivot) ?: continue
                if (incoming.metres + outgoing.metres > 2500) continue
                first = measured(shape.take(c.index + 1) + incoming.points)
                if (first.metres > LIMIT) continue
                second = measured(outgoing.points + shape.drop(c.index))
                if (second.metres >= route.metres - 1000) continue
            }
            return leg.copy(to = via, path = first, renewAfter = true) to
                leg.copy(from = via, path = second)
        }
        return null
    }
}

internal fun measured(points: List<GeoPoint>) =
    RidePath(points, points.zipWithNext { a, b -> a.distanceTo(b) }.sum())
