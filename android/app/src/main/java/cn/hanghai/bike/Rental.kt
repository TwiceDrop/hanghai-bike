package cn.hanghai.bike

import kotlin.math.abs

internal const val BIKE_METRES_PER_MINUTE = 235.0

enum class RidePace(val label: String, val metresPerMinute: Double) {
    Relaxed("悠闲", 185.0),
    Standard("标准", BIKE_METRES_PER_MINUTE),
    Fast("较快", 285.0),
}

enum class RideStyle(val label: String, private val roadWeights: DoubleArray) {
    Standard("标准路网", doubleArrayOf(1.0, 1.0, 1.10, 1.35, 1.48)),
    Greenway("优先绿道支路", doubleArrayOf(1.0, 1.0, 1.28, 2.15, 1.85));

    val weights: DoubleArray
        get() = roadWeights.copyOf()
}

data class RentalTiming
@JvmOverloads
constructor(
    val rideLimitMinutes: Int = DEFAULT_LIMIT,
    val pace: RidePace = RidePace.Standard,
    val style: RideStyle = RideStyle.Standard,
) {
    companion object {
        const val DEFAULT_LIMIT = 55
        val limits = 15..60
    }

    init {
        require(rideLimitMinutes in limits)
    }

    internal val limitMetres = rideLimitMinutes * pace.metresPerMinute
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
        bikes.outdoorStations.groupBy(Station::city).mapValues { (_, stations) ->
            stations.groupBy { cell(cellX(it.point), cellY(it.point)) }
        }

    private data class Candidate(val station: Station, val index: Int, val cost: Double)

    fun split(
        leg: JourneyLeg,
        timing: RentalTiming,
        avoided: Set<String> = emptySet(),
    ): List<JourneyLeg> {
        if (!leg.path.needsRenewal(timing)) return listOf(leg)
        val result = mutableListOf<JourneyLeg>()
        val used = avoided.toMutableSet()
        leg.from.stationId?.let(used::add)
        leg.to.stationId?.let(used::add)
        bikes.withSearch { search ->
            var current = leg
            while (current.path.needsRenewal(timing)) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val parts =
                    cut(current, timing, timing.limitMetres, search, used)
                        // A sparse first stretch can exceed a short preference. Keep finding later
                        // stops.
                        ?: if (timing.rideLimitMinutes < RentalTiming.limits.last) {
                            val fallback =
                                minOf(
                                    RentalTiming.limits.last * timing.pace.metresPerMinute,
                                    current.path.planningMetres() - 1000,
                                )
                            if (fallback > timing.limitMetres)
                                cut(current, timing, fallback, search, used)
                            else null
                        } else null
                if (parts == null) break
                result.add(parts.first)
                parts.first.to.stationId?.let(used::add)
                current = parts.second
            }
            result.add(current)
        }
        return result
    }

    private fun cut(
        leg: JourneyLeg,
        timing: RentalTiming,
        limit: Double,
        search: SearchWorkspace,
        avoided: Set<String> = emptySet(),
    ): Pair<JourneyLeg, JourneyLeg>? {
        val route = leg.path
        val shape = route.points
        val bestByStation = LinkedHashMap<String, Candidate>()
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
                if (gap <= 1250 && s.id !in avoided && at + gap <= limit) {
                    val cost = gap * 3 + abs(timing.targetMetres - at)
                    val existing = bestByStation[s.id]
                    if (existing == null || cost < existing.cost) {
                        bestByStation[s.id] = Candidate(s, index, cost)
                    }
                }
            }
        }
        var prefix = DoubleArray(0)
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
            val lengths = DoubleArray(shape.size)
            for (i in 1 until shape.lastIndex) {
                distance += shape[i - 1].distanceTo(shape[i])
                lengths[i] = distance
                if (distance > limit) break
                sample(shape[i], distance, i)
            }
            prefix = lengths
        }
        for (c in bestByStation.values.sortedBy { it.cost }.take(16)) {
            val via = c.station.asPlace()
            val first: RidePath
            val second: RidePath
            if (route.straightLine) {
                first = bikes.between(leg.from.point, via.point, search, timing.style) ?: continue
                if (first.planningMetres() > limit) continue
                second = bikes.between(via.point, leg.to.point, search, timing.style) ?: continue
                if (second.planningMetres() >= route.planningMetres() - 1000) continue
            } else {
                val pivot = shape[c.index]
                val incoming = bikes.connector(pivot, via.point, search, timing.style) ?: continue
                val outgoing = bikes.connector(via.point, pivot, search, timing.style) ?: continue
                if (incoming.metres + outgoing.metres > 2500) continue
                val parts =
                    trySplitRidePathAt(
                        route,
                        c.index,
                        prefix[c.index],
                        limit,
                        incoming,
                        outgoing,
                    ) ?: continue
                first = parts.first
                second = parts.second
            }
            return leg.copy(to = via, path = first, renewAfter = true) to
                leg.copy(from = via, path = second)
        }
        return null
    }
}

internal fun trySplitRidePathAt(
    route: RidePath,
    pivotIndex: Int,
    pivotMetres: Double,
    limit: Double,
    incoming: RidePath,
    outgoing: RidePath,
): Pair<RidePath, RidePath>? {
    val shape = route.points
    val pivot = shape[pivotIndex]
    val firstMetres = pivotMetres + pivot.distanceTo(incoming.points.first()) + incoming.metres
    if (firstMetres > limit) return null
    val tailMetres = (route.metres - pivotMetres).coerceAtLeast(0.0)
    val secondMetres = outgoing.metres + outgoing.points.last().distanceTo(pivot) + tailMetres
    if (secondMetres >= route.metres - 1000) return null
    val firstPoints =
        buildList(pivotIndex + 1 + incoming.points.size) {
            addAll(shape.subList(0, pivotIndex + 1))
            addAll(incoming.points)
        }
    val secondPoints =
        buildList(outgoing.points.size + shape.size - pivotIndex) {
            addAll(outgoing.points)
            addAll(shape.subList(pivotIndex, shape.size))
        }
    return RidePath(firstPoints, firstMetres) to RidePath(secondPoints, secondMetres)
}

internal fun measured(points: List<GeoPoint>) =
    RidePath(points, points.zipWithNext { a, b -> a.distanceTo(b) }.sum())
