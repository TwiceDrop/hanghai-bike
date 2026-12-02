package cn.hanghai.bike

import kotlin.math.ceil

internal const val WALK_METRES_PER_MINUTE = 75.0
private const val MAX_ACCESS_DISTANCE = 12_000.0

data class Place(val point: GeoPoint, val name: String, val stationId: String? = null)

fun Station.asPlace() = Place(point, displayName, id)

enum class TravelMode {
    Walk,
    Ride,
    Transfer,
    Rail,
}

data class JourneyLeg(
    val from: Place,
    val to: Place,
    val mode: TravelMode,
    val path: RidePath,
    val city: String = "",
    val renewAfter: Boolean = false,
    val train: TrainSection? = null,
)

data class Journey(
    val origin: Place,
    val destination: Place,
    val returnStation: Station,
    val legs: List<JourneyLeg>,
    val fare: Int = 0,
    val rentalTiming: RentalTiming = RentalTiming(),
    val rideUnavailable: Boolean = false,
) {
    val hasEstimates = legs.any { it.path.straightLine }
    val metres = legs.sumOf { it.path.metres }
    val walkMetres =
        legs
            .filter { it.mode == TravelMode.Transfer || it.mode == TravelMode.Walk }
            .sumOf { it.path.metres }
    internal val travelMinutes =
        legs.sumOf { leg ->
            when (leg.mode) {
                TravelMode.Ride -> leg.path.planningMetres() / rentalTiming.pace.metresPerMinute
                TravelMode.Rail -> (leg.train?.seconds ?: 0) / 60.0
                TravelMode.Walk,
                TravelMode.Transfer -> leg.path.planningMetres() / WALK_METRES_PER_MINUTE
            }
        } +
            legs.count { it.renewAfter } * 2 +
            (if (fare > 0) 7 else 0) +
            legs.count { it.mode == TravelMode.Transfer } * 4
    val minutes = ceil(travelMinutes).toInt().coerceAtLeast(if (legs.isEmpty()) 0 else 1)
    val points = legs.flatMap { it.path.points }
}

internal fun shouldShowReturnPin(route: Journey): Boolean =
    route.legs.any { it.mode == TravelMode.Ride }

internal enum class RouteSort(val title: String) {
    Time("按时间排序"),
    Price("按价格排序"),
    Value("按性价比排序"),
}

internal fun sortedJourneys(routes: Collection<Journey>, sort: RouteSort): List<Journey> {
    if (routes.size < 2) return routes.toList()
    val byTime = compareBy(Journey::minutes, Journey::fare)
    val byPrice = compareBy(Journey::fare, Journey::minutes)
    val order =
        when (sort) {
            RouteSort.Time -> byTime
            RouteSort.Price -> byPrice
            RouteSort.Value -> {
                val fastest = routes.minWith(byTime)
                val cheapest = routes.minWith(byPrice)
                // When one route wins on both measures, use the full ranges to rank the rest.
                val priceRange =
                    (fastest.fare - cheapest.fare).takeIf { it > 0 }
                        ?: (routes.maxOf(Journey::fare) - cheapest.fare)
                val timeRange =
                    (cheapest.minutes - fastest.minutes).takeIf { it > 0 }
                        ?: (routes.maxOf(Journey::minutes) - fastest.minutes)
                compareBy<Journey> {
                        maxOf(
                            (it.fare - cheapest.fare).toDouble() / priceRange.coerceAtLeast(1),
                            (it.minutes - fastest.minutes).toDouble() / timeRange.coerceAtLeast(1),
                        )
                    }
                    .then(byPrice)
            }
        }
    return routes.sortedWith(order)
}

class JourneyPlanner(
    private val catalog: Catalog,
    private val bikes: Planner,
    private val walks: WalkNetwork,
) {
    data class NearbyStation(val station: Station, val walk: RidePath)

    private val renewals = RentalStops(catalog, bikes)
    private val active = bikes.outdoorStations

    private fun nearest(
        from: GeoPoint,
        avoided: Set<String> = emptySet(),
        excludeStationId: String? = null,
    ) =
        active
            .asSequence()
            .filter { it.id != excludeStationId && it.id !in avoided }
            .map { it to it.point.distanceTo(from) }
            .sortedBy { it.second }

    private fun walkLimit(direct: Double) = (direct * 1.8 + 1500).coerceIn(5000.0, 18_000.0)

    fun nearbyStations(
        from: GeoPoint,
        limit: Int = 3,
        excludeStationId: String? = null,
        avoided: Set<String> = emptySet(),
    ): List<NearbyStation> {
        if (limit <= 0) return emptyList()
        val closest = nearest(from, avoided, excludeStationId).take(10).toList()
        if (closest.isEmpty()) return emptyList()
        val start = walks.anchor(from)
        val best = ArrayList<NearbyStation>(limit + 1)
        walks.withSearch { search ->
            for ((station, direct) in closest) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val cutoff =
                    if (best.size >= limit) best[limit - 1].walk.metres else Double.POSITIVE_INFINITY
                if (direct >= cutoff) break
                val walk =
                    walks.path(
                        from,
                        station.point,
                        minOf(walkLimit(direct), cutoff),
                        start,
                        walks.anchor(station.point),
                        search,
                    )
                if (walk != null) {
                    best.add(NearbyStation(station, walk))
                    best.sortBy { it.walk.metres }
                    if (best.size > limit) best.removeAt(limit)
                }
            }
        }
        if (best.isNotEmpty()) return best
        return closest.take(limit).map { (station, _) ->
            NearbyStation(station, RidePath.unverified(from, station.point))
        }
    }

    private fun access(
        place: Place,
        leaving: Boolean,
        avoided: Set<String> = emptySet(),
    ): NearbyStation {
        val exact = place.stationId?.let(catalog.byId::get)
        if (exact != null && exact.id !in avoided && bikes.outdoor(exact))
            return NearbyStation(exact, RidePath(listOf(place.point), 0.0))

        val eligible = nearest(place.point, avoided).take(32).toList()
        val candidates =
            if (avoided.isNotEmpty() && eligible.none { it.second <= MAX_ACCESS_DISTANCE })
                nearest(place.point).take(32).toList()
            else eligible
        val first = candidates.firstOrNull() ?: throw NoOutdoorRoute()
        val sharedAnchor = walks.anchor(place.point)
        var best: NearbyStation? = null
        // Prefer an actual pedestrian route. Bound graph work even for a pin on an island or
        // outside the map.
        walks.withSearch { search ->
            for ((station, direct) in candidates) {
                val bestMetres = best?.walk?.metres ?: Double.POSITIVE_INFINITY
                if (direct >= bestMetres || direct > MAX_ACCESS_DISTANCE) break
                val limit = minOf(walkLimit(direct), bestMetres)
                val route =
                    if (leaving)
                        walks.path(
                            place.point,
                            station.point,
                            limit,
                            sharedAnchor,
                            walks.anchor(station.point),
                            search,
                        )
                    else
                        walks.path(
                            station.point,
                            place.point,
                            limit,
                            walks.anchor(station.point),
                            sharedAnchor,
                            search,
                        )
                if (route != null && route.metres < bestMetres) best = NearbyStation(station, route)
            }
        }
        return best
            ?: NearbyStation(
                first.first,
                if (leaving) RidePath.unverified(place.point, first.first.point)
                else RidePath.unverified(first.first.point, place.point),
            )
    }

    internal fun returnStationAt(destination: Place, avoided: Set<String>): Station =
        access(destination, false, avoided).station

    private fun minDockWalkDistance(place: Place, avoided: Set<String>): Double? {
        val exact = place.stationId?.let(catalog.byId::get)
        if (exact != null && exact.id !in avoided && bikes.outdoor(exact)) return 0.0
        val first = nearest(place.point, avoided).firstOrNull()?.second
        if (first != null && first <= MAX_ACCESS_DISTANCE) return first
        return if (avoided.isNotEmpty()) nearest(place.point).firstOrNull()?.second else null
    }

    internal fun railAccess(
        from: Place,
        to: Place,
        timing: RentalTiming,
        avoided: Set<String> = emptySet(),
    ): List<JourneyLeg> {
        val distance = from.point.distanceTo(to.point)
        if (distance < 1) return emptyList()
        if (distance <= 1500.0) {
            val dFrom = minDockWalkDistance(from, avoided)
            val dTo = minDockWalkDistance(to, avoided)
            if (dFrom != null && dTo != null) {
                val lowerMinutes =
                    (dFrom + dTo) / WALK_METRES_PER_MINUTE +
                        (distance - dFrom - dTo).coerceAtLeast(0.0) / timing.pace.metresPerMinute
                val fastWalkLimit = minOf(5000.0, lowerMinutes * WALK_METRES_PER_MINUTE)
                if (distance <= fastWalkLimit) {
                    val walk = walks.path(from.point, to.point, fastWalkLimit)
                    // The search bound excludes the distances between the pins and the graph.
                    if (walk != null && walk.metres <= fastWalkLimit) {
                        return listOf(JourneyLeg(from, to, TravelMode.Walk, walk))
                    }
                }
            }
        }
        val rental = plan(from, to, timing, avoided)
        if (rental.legs.none { it.mode == TravelMode.Ride }) return rental.legs

        // Even a straight walk cannot beat a faster, verified rental connection.
        val walkLimit =
            if (rental.hasEstimates) 5000.0
            else minOf(5000.0, rental.travelMinutes * WALK_METRES_PER_MINUTE)
        if (distance > walkLimit) return rental.legs
        val walk = walks.path(from.point, to.point, walkLimit) ?: return rental.legs
        return if (
            rental.hasEstimates || walk.metres / WALK_METRES_PER_MINUTE <= rental.travelMinutes
        )
            listOf(JourneyLeg(from, to, TravelMode.Walk, walk))
        else rental.legs
    }

    @JvmOverloads
    fun plan(
        origin: Place,
        destination: Place,
        timing: RentalTiming = RentalTiming(),
        avoided: Set<String> = emptySet(),
    ): Journey = planResolved(catalog.resolve(origin), catalog.resolve(destination), timing, avoided)

    private fun planResolved(origin: Place, destination: Place, timing: RentalTiming, avoided: Set<String>): Journey {
        val end = access(destination, false, avoided)
        if (origin.point.distanceTo(destination.point) < 1)
            return Journey(origin, destination, end.station, emptyList(), rentalTiming = timing)
        val start = access(origin, true, avoided)
        fun walkOnly(path: RidePath, blocked: Boolean = false) =
            Journey(
                origin,
                destination,
                end.station,
                listOf(JourneyLeg(origin, destination, TravelMode.Walk, path)),
                rentalTiming = timing,
                rideUnavailable = blocked,
            )
        if (start.station.id == end.station.id)
            return walkOnly(
                walks.path(origin.point, destination.point)
                    ?: RidePath.unverified(origin.point, destination.point)
            )
        val rides =
            try {
                bikes.plan(start.station, end.station, allowEstimates = true, style = timing.style)
            } catch (e: NoOutdoorRoute) {
                return walkOnly(walks.path(origin.point, destination.point) ?: throw e, blocked = true)
            }

        val legs = buildList {
            if (start.walk.metres > 0)
                add(JourneyLeg(origin, start.station.asPlace(), TravelMode.Walk, start.walk))
            for (leg in rides.legs) {
                val from = leg.from.asPlace()
                val to = leg.to.asPlace()
                val ride = leg.ride
                if (ride == null) {
                    val transfer =
                        walks.path(from.point, to.point)
                            ?: RidePath.unverified(from.point, to.point)
                    add(JourneyLeg(from, to, TravelMode.Transfer, transfer))
                } else {
                    val path =
                        if (ride.straightLine) ride
                        else RidePath(listOf(from.point) + ride.points + to.point, leg.metres)
                    addAll(
                        renewals.split(
                            JourneyLeg(from, to, TravelMode.Ride, path, leg.from.city),
                            timing,
                            avoided,
                        )
                    )
                }
            }
            if (end.walk.metres > 0)
                add(JourneyLeg(end.station.asPlace(), destination, TravelMode.Walk, end.walk))
        }
        return Journey(origin, destination, end.station, legs, rentalTiming = timing)
    }
}

internal fun JourneyLeg.title() =
    when (mode) {
        TravelMode.Walk -> "步行至${to.name}"
        TravelMode.Transfer -> "还车后步行至${to.name}换借"
        TravelMode.Ride -> if (renewAfter) "到${to.name}还车，再借车" else "骑行至${to.name}还车"
        TravelMode.Rail -> "${train!!.line} · ${to.name}下车（${train.stops}站）"
    }
