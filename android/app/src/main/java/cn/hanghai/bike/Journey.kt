package cn.hanghai.bike

import kotlin.math.ceil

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
) {
    val hasEstimates = legs.any { it.path.straightLine }
    val metres = legs.sumOf { it.path.metres }
    val walkMetres =
        legs
            .filter { it.mode == TravelMode.Transfer || it.mode == TravelMode.Walk }
            .sumOf { it.path.metres }
    val minutes =
        ceil(
                legs.filter { it.mode == TravelMode.Ride }.sumOf { it.path.metres } /
                    BIKE_METRES_PER_MINUTE +
                    legs.sumOf { it.train?.seconds ?: 0 } / 60.0 +
                    legs.count { it.renewAfter } * 2 +
                    (if (fare > 0) 7 else 0) +
                    walkMetres / 75.0 +
                    (if (legs.any { it.mode == TravelMode.Transfer }) 4 else 0)
            )
            .toInt()
            .coerceAtLeast(1)
    val points = legs.flatMap { it.path.points }
}

class JourneyPlanner(
    private val catalog: Catalog,
    private val bikes: Planner,
    private val walks: WalkNetwork,
) {
    private data class Access(val station: Station, val walk: RidePath)

    private val renewals = RentalStops(catalog, bikes)
    private val active = catalog.stations.filterNot(Station::inactive)

    private fun access(place: Place, leaving: Boolean): Access {
        val exact = place.stationId?.let(catalog.byId::get)
        if (exact != null && !exact.inactive)
            return Access(exact, RidePath(listOf(place.point), 0.0))

        val nearest = active.map { it to it.point.distanceTo(place.point) }.sortedBy { it.second }
        val first = nearest.first()
        var best: Access? = null
        // Prefer an actual pedestrian route. Bound graph work even for a pin on an island or
        // outside the map.
        for ((station, direct) in nearest.take(32)) {
            if (direct >= (best?.walk?.metres ?: Double.POSITIVE_INFINITY) || direct > 12_000) break
            val limit = (direct * 1.8 + 1500).coerceIn(5000.0, 18_000.0)
            val route =
                if (leaving) walks.path(place.point, station.point, limit)
                else walks.path(station.point, place.point, limit)
            if (route != null && route.metres < (best?.walk?.metres ?: Double.POSITIVE_INFINITY))
                best = Access(station, route)
        }
        return best
            ?: Access(
                first.first,
                if (leaving) RidePath.unverified(place.point, first.first.point)
                else RidePath.unverified(first.first.point, place.point),
            )
    }

    internal fun railAccess(from: Place, to: Place): List<JourneyLeg> {
        if (from.point.distanceTo(to.point) < 1) return emptyList()
        if (from.point.distanceTo(to.point) <= 1000) {
            walks.path(from.point, to.point, 1500.0)?.let {
                return listOf(JourneyLeg(from, to, TravelMode.Walk, it))
            }
        }
        return plan(from, to).legs
    }

    fun plan(origin: Place, destination: Place): Journey {
        val end = access(destination, false)
        if (origin.point.distanceTo(destination.point) < 1)
            return Journey(origin, destination, end.station, emptyList())
        val start = access(origin, true)
        if (start.station.id == end.station.id) {
            val direct =
                walks.path(origin.point, destination.point)
                    ?: RidePath.unverified(origin.point, destination.point)
            return Journey(
                origin,
                destination,
                end.station,
                listOf(JourneyLeg(origin, destination, TravelMode.Walk, direct)),
            )
        }

        val legs = buildList {
            if (start.walk.metres > 0)
                add(JourneyLeg(origin, start.station.asPlace(), TravelMode.Walk, start.walk))
            val rides = bikes.plan(start.station, end.station, allowEstimates = true)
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
                        renewals.split(JourneyLeg(from, to, TravelMode.Ride, path, leg.from.city))
                    )
                }
            }
            if (end.walk.metres > 0)
                add(JourneyLeg(end.station.asPlace(), destination, TravelMode.Walk, end.walk))
        }
        return Journey(origin, destination, end.station, legs)
    }
}

internal fun JourneyLeg.title() =
    when (mode) {
        TravelMode.Walk -> "步行至${to.name}"
        TravelMode.Transfer -> "还车后步行至${to.name}换借"
        TravelMode.Ride -> if (renewAfter) "到${to.name}还车，再借车" else "骑行至${to.name}还车"
        TravelMode.Rail -> "${train!!.line} · ${to.name}下车（${train.stops}站）"
    }
