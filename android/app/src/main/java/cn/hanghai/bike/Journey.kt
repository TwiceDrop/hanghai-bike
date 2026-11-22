package cn.hanghai.bike

import kotlin.math.ceil

data class Place(val point: GeoPoint, val name: String, val stationId: String? = null)

fun Station.asPlace() = Place(point, displayName, id)

enum class TravelMode {
    Walk,
    Ride,
    Transfer,
}

data class JourneyLeg(
    val from: Place,
    val to: Place,
    val mode: TravelMode,
    val path: RidePath,
    val city: String = "",
)

data class Journey(val origin: Place, val destination: Place, val legs: List<JourneyLeg>) {
    val metres = legs.sumOf { it.path.metres }
    val walkMetres = legs.filter { it.mode != TravelMode.Ride }.sumOf { it.path.metres }
    val minutes =
        ceil(
                (metres - walkMetres) / 235.0 +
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

    private fun options(place: Place, leaving: Boolean): List<Access> {
        val exact = place.stationId?.let(catalog.byId::get)
        if (exact != null && !exact.inactive)
            return listOf(Access(exact, RidePath(listOf(place.point), 0.0)))
        val nearby =
            catalog.stations
                .asSequence()
                .filterNot(Station::inactive)
                .map { it to it.point.distanceTo(place.point) }
                .filter { it.second <= 3000 }
                .sortedBy { it.second }
        val best = mutableListOf<Access>()
        for ((station, direct) in nearby) {
            if (best.size == 3 && direct >= best.last().walk.metres) break
            val route =
                if (leaving) walks.path(place.point, station.point)
                else walks.path(station.point, place.point)
            if (route != null) {
                best.add(Access(station, route))
                best.sortBy { it.walk.metres }
                if (best.size > 3) best.removeAt(3)
            }
        }
        return best
    }

    fun plan(origin: Place, destination: Place): Journey {
        check(origin.point.distanceTo(destination.point) >= 1.0) { "起点和终点重合，请重新选点" }
        val starts = options(origin, true)
        check(starts.isNotEmpty()) { "起点附近未找到步行可达的借车点，请在覆盖区内调整起点" }
        val ends = options(destination, false)
        check(ends.isNotEmpty()) { "终点附近未找到步行可达的还车点，请在覆盖区内调整终点" }
        val pairs =
            starts
                .flatMap { s -> ends.map { e -> s to e } }
                .sortedBy { (s, e) -> s.walk.metres + e.walk.metres }
        for ((start, end) in pairs) {
            val legs = mutableListOf<JourneyLeg>()
            if (start.station == end.station) {
                val direct = walks.path(origin.point, destination.point) ?: continue
                return Journey(
                    origin,
                    destination,
                    listOf(JourneyLeg(origin, destination, TravelMode.Walk, direct)),
                )
            }
            val rides =
                try {
                    bikes.plan(start.station, end.station)
                } catch (_: IllegalStateException) {
                    continue
                }
            if (start.walk.metres > 0)
                legs += JourneyLeg(origin, start.station.asPlace(), TravelMode.Walk, start.walk)
            var connected = true
            for (leg in rides.legs) {
                val ride = leg.ride
                if (ride != null) {
                    val path = listOf(leg.from.point) + ride.points + leg.to.point
                    legs +=
                        JourneyLeg(
                            leg.from.asPlace(),
                            leg.to.asPlace(),
                            TravelMode.Ride,
                            RidePath(path, leg.metres),
                            leg.from.city,
                        )
                } else {
                    val transfer = walks.path(leg.from.point, leg.to.point)
                    if (transfer == null) {
                        connected = false
                        break
                    }
                    legs +=
                        JourneyLeg(
                            leg.from.asPlace(),
                            leg.to.asPlace(),
                            TravelMode.Transfer,
                            transfer,
                        )
                }
            }
            if (!connected) continue
            if (end.walk.metres > 0)
                legs += JourneyLeg(end.station.asPlace(), destination, TravelMode.Walk, end.walk)
            return Journey(origin, destination, legs)
        }
        error("附近站点之间没有连通的离线路线，请调整起点或终点")
    }
}

internal fun JourneyLeg.title() =
    when (mode) {
        TravelMode.Walk -> "步行至${to.name}"
        TravelMode.Transfer -> "还车后步行至${to.name}换借"
        TravelMode.Ride -> "骑行至${to.name}还车"
    }
