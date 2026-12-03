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

/**
 * A bounded shortlist, always built from the same catalog and JourneyPlanner as the zero-fare plan.
 */
internal class MixedTaxiPlanner(
    private val stations: List<Station>,
    private val rental: (Place, Place, RentalTiming, Set<String>) -> Journey,
    private val streetPoints: (GeoPoint) -> List<GeoPoint>,
    private val walk: (GeoPoint, GeoPoint) -> RidePath?,
    private val drive: (GeoPoint, GeoPoint) -> List<DriveEstimate>,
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
        fun routes(segment: TaxiSegment) =
            drive(segment.pickup.point, segment.dropoff.point).map { tariff.road(it, now) }
        val direct = TaxiSegment(start, end)
        val options = mutableListOf(MixedOption(TaxiTemplate.Direct, null, direct, routes(direct)))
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
                            routes(taxi),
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
