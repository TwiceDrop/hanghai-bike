package cn.hanghai.bike

import java.time.ZonedDateTime
import kotlin.math.roundToInt

internal fun offerTaxi(base: Journey?, gap: Double, policy: TaxiPolicy): Boolean {
    if (gap < 1) return false
    val longest =
        base?.legs?.filter { it.mode == TravelMode.Ride }?.maxOfOrNull { it.path.planningMetres() }
            ?: gap
    return base == null ||
        base.rideUnavailable ||
        base.hasEstimates ||
        policy.lessCycling ||
        longest.roundToInt() > policy.shortMetres
}

internal fun directTaxi(start: Place, end: Place, now: ZonedDateTime): MixedOption {
    val segment = TaxiSegment(start, end)
    return MixedOption(TaxiTemplate.Direct, null, segment, TaxiTariff().quote(segment, now))
}

/**
 * A bounded shortlist, always built from the same catalog and JourneyPlanner as the zero-fare plan.
 */
internal class MixedTaxiPlanner(
    private val stations: List<Station>,
    private val rental: (Place, Place, RentalTiming, Set<String>) -> Journey,
    private val streetPoints: (GeoPoint) -> List<GeoPoint>,
    private val walk: (GeoPoint, GeoPoint) -> RidePath?,
    private val tariff: TaxiTariff = TaxiTariff(),
) {
    fun options(
        start: Place,
        end: Place,
        base: Journey?,
        timing: RentalTiming,
        avoided: Set<String>,
        policy: TaxiPolicy,
        now: ZonedDateTime,
    ): List<MixedOption> {
        val gap = start.point.distanceTo(end.point)
        if (!offerTaxi(base, gap, policy)) return emptyList()
        val options = mutableListOf(directTaxi(start, end, now))
        for (first in listOf(true, false)) {
            val anchor = if (first) start else end
            val other = if (first) end else start
            val tried = HashSet<String>()
            // Above the long threshold keep the rental local; still compare the entire bike
            // baseline.
            val budget = minOf(gap * .65, policy.longMetres.toDouble())
            for (factor in listOf(.65, 1.0)) {
                val fraction = budget * factor / gap
                val target =
                    GeoPoint(
                        anchor.point.lon + (other.point.lon - anchor.point.lon) * fraction,
                        anchor.point.lat + (other.point.lat - anchor.point.lat) * fraction,
                    )
                val shortlist =
                    stations
                        .asSequence()
                        .filter { !it.inactive && it.id !in avoided }
                        .filter {
                            it.point.distanceTo(anchor.point) in
                                70.0..policy.longMetres.toDouble() &&
                                it.point.distanceTo(other.point) < gap - 50
                        }
                        .sortedBy { it.point.distanceTo(target) }
                        .take(3)
                for (station in shortlist) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    if (!tried.add(station.id)) continue
                    val dock = station.asPlace()
                    val trip =
                        try {
                            if (first) rental(start, dock, timing, avoided)
                            else rental(dock, end, timing, avoided)
                        } catch (_: NoOutdoorRoute) {
                            continue
                        }
                    val rides = trip.legs.filter { it.mode == TravelMode.Ride }
                    if (
                        rides.isEmpty() ||
                            rides.any {
                                it.city != station.city ||
                                    it.path.straightLine ||
                                    it.from.stationId == null ||
                                    it.to.stationId == null ||
                                    it.from.stationId in avoided ||
                                    it.to.stationId in avoided
                            } ||
                            trip.legs.any {
                                it.mode == TravelMode.Transfer || it.mode == TravelMode.Rail
                            } ||
                            rides.sumOf { it.path.planningMetres() } > policy.longMetres ||
                            (if (first) rides.last().to.stationId
                            else rides.first().from.stationId) != station.id
                    )
                        continue
                    val connection = meetingWalk(dock, first) ?: continue
                    val taxi =
                        if (first) TaxiSegment(connection.to, end)
                        else TaxiSegment(start, connection.from)
                    if (taxi.pickup.point.distanceTo(taxi.dropoff.point) < 100) continue
                    options +=
                        MixedOption(
                            if (first) TaxiTemplate.RideFirst else TaxiTemplate.RideLast,
                            trip,
                            taxi,
                            tariff.quote(taxi, now),
                            connection,
                        )
                    break
                }
            }
        }
        return options.distinctBy { it.template to it.taxi }
    }

    private fun meetingWalk(dock: Place, first: Boolean): JourneyLeg? {
        val points = streetPoints(dock.point)
        for (p in points) {
            val curb = Place(p, "${dock.name}附近路边")
            val from = if (first) dock else curb
            val to = if (first) curb else dock
            val path = walk(from.point, to.point) ?: continue
            if (path.metres <= 600) return JourneyLeg(from, to, TravelMode.Walk, path)
        }
        // A disconnected or unmapped approach is not an actionable bike/taxi interchange.
        return null
    }
}

/**
 * Project onto mapped secondary/tertiary streets (kind 9), never motorway geometry. These are
 * candidate meeting points. Legal curb access still needs on-site confirmation.
 */
internal fun CityMap.taxiStreetPoints(p: GeoPoint): List<GeoPoint> {
    val lon = 320 / METRES_PER_LON
    val lat = 320 / METRES_PER_LAT
    val nearest = mutableListOf<GeoPoint>()
    geometry(GeoBounds(p.lon - lon, p.lat - lat, p.lon + lon, p.lat + lat), 1, exact = true) {
        kind,
        data ->
        if (kind != 9) return@geometry
        var pos = 0
        fun unsigned(): Int {
            var result = 0
            var shift = 0
            do {
                val byte = data[pos++].toInt() and 255
                result = result or ((byte and 127) shl shift)
                if (byte < 128) return result
                shift += 7
            } while (shift < 32)
            error("无效道路几何数据")
        }
        fun delta(): Int = unsigned().let { (it ushr 1) xor -(it and 1) }
        while (pos < data.size) {
            var x = 0
            var y = 0
            repeat(unsigned()) { index ->
                val dx = delta()
                val dy = delta()
                if (index > 0) {
                    val east = dx * METRES_PER_LON / 1e6
                    val north = dy * METRES_PER_LAT / 1e6
                    val length2 = east * east + north * north
                    if (length2 > 0) {
                        val f =
                            (((p.lon - x / 1e6) * METRES_PER_LON * east +
                                    (p.lat - y / 1e6) * METRES_PER_LAT * north) / length2)
                                .coerceIn(0.0, 1.0)
                        val q = GeoPoint((x + dx * f) / 1e6, (y + dy * f) / 1e6)
                        if (p.distanceTo(q) <= 320) nearest += q
                    }
                }
                x += dx
                y += dy
            }
        }
    }
    return nearest.distinct().sortedBy(p::distanceTo).take(5)
}
