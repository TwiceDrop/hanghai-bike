package cn.hanghai.bike

import kotlin.math.abs

internal const val BIKE_METRES_PER_MINUTE = 235.0

data class RentalTiming(val rideLimitMinutes: Int = DEFAULT_LIMIT) {
    companion object {
        const val DEFAULT_LIMIT = 55
        val limits = 15..60
    }

    init {
        require(rideLimitMinutes in limits)
    }

    internal val limitMetres = rideLimitMinutes * BIKE_METRES_PER_MINUTE
    // Preserve the previous 48-minute target at the default 55-minute limit.
    internal val targetMetres = limitMetres * 48.0 / DEFAULT_LIMIT
}

internal fun RidePath.planningMetres() = metres * if (straightLine) 1.35 else 1.0

internal fun RidePath.needsRenewal(timing: RentalTiming) = planningMetres() > timing.limitMetres

/** Split on the actual route. Both directions of the side trip must be rideable. */
internal class RentalStops(catalog: Catalog, private val bikes: Planner) {
    private fun cellX(p: GeoPoint) = kotlin.math.floor(p.lon * METRES_PER_LON / 1250).toInt()

    private fun cellY(p: GeoPoint) = kotlin.math.floor(p.lat * METRES_PER_LAT / 1250).toInt()

    private fun cell(x: Int, y: Int) = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)

    private val byCity =
        catalog.stations.filter(bikes::outdoor).groupBy(Station::city).mapValues { (_, stations) ->
            stations.groupBy { cell(cellX(it.point), cellY(it.point)) }
        }

    private data class Candidate(val station: Station, val index: Int, val cost: Double)

    fun split(leg: JourneyLeg, timing: RentalTiming): List<JourneyLeg> {
        if (!leg.path.needsRenewal(timing)) return listOf(leg)
        val result = mutableListOf<JourneyLeg>()
        val used = mutableSetOf(leg.from.stationId, leg.to.stationId)
        val search = bikes.newSearch()
        var current = leg
        while (current.path.needsRenewal(timing)) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val parts =
                cut(current, used, timing, timing.limitMetres, search)
                    // A sparse first stretch can exceed a short preference. Keep finding later
                    // stops.
                    ?: if (timing.rideLimitMinutes < RentalTiming.limits.last) {
                        val fallback =
                            minOf(
                                RentalTiming.limits.last * BIKE_METRES_PER_MINUTE,
                                current.path.planningMetres() - 1000,
                            )
                        if (fallback > timing.limitMetres)
                            cut(current, used, timing, fallback, search)
                        else null
                    } else null
            if (parts == null) break
            result.add(parts.first)
            used.add(parts.first.to.stationId)
            current = parts.second
        }
        result.add(current)
        return result
    }

    private fun cut(
        leg: JourneyLeg,
        used: Set<String?>,
        timing: RentalTiming,
        limit: Double,
        search: SearchWorkspace,
    ): Pair<JourneyLeg, JourneyLeg>? {
        val route = leg.path
        val shape = route.points
        val candidates = mutableListOf<Candidate>()
        val stations = byCity[leg.city].orEmpty()
        val earliest = minOf(2200.0, timing.limitMetres / 3)
        var distance = 0.0
        var lastSample = -1000.0
        fun sample(point: GeoPoint, at: Double, index: Int) {
            if (at < earliest || at > limit || at - lastSample < 320) return
            lastSample = at
            val cx = cellX(point)
            val cy = cellY(point)
            for (x in cx - 1..cx + 1) for (y in cy - 1..cy + 1) for (s in
                stations[cell(x, y)].orEmpty()) {
                val gap = s.point.distanceTo(point)
                if (gap <= 1250 && s.id !in used && at + gap <= limit)
                    candidates.add(Candidate(s, index, gap * 3 + abs(timing.targetMetres - at)))
            }
        }
        if (route.straightLine) {
            val from = leg.from.point
            val to = leg.to.point
            val estimated = route.planningMetres()
            for (at in minOf(2400, (timing.limitMetres / 3).toInt())..limit.toInt() step 400) {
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
                if (distance > limit) break
                sample(shape[i], distance, i)
            }
        }
        for (c in
            candidates.sortedBy { it.cost }.asSequence().distinctBy { it.station.id }.take(16)) {
            val via = c.station.asPlace()
            val first: RidePath
            val second: RidePath
            if (route.straightLine) {
                first = bikes.between(leg.from.point, via.point, search) ?: continue
                if (first.planningMetres() > limit) continue
                second = bikes.between(via.point, leg.to.point, search) ?: continue
                if (second.planningMetres() >= route.planningMetres() - 1000) continue
            } else {
                val pivot = shape[c.index]
                val incoming = bikes.connector(pivot, via.point, search) ?: continue
                val outgoing = bikes.connector(via.point, pivot, search) ?: continue
                if (incoming.metres + outgoing.metres > 2500) continue
                first = measured(shape.take(c.index + 1) + incoming.points)
                if (first.metres > limit) continue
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
