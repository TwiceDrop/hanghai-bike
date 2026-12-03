package cn.hanghai.bike

import androidx.compose.ui.graphics.Color

internal enum class RouteMode(val label: String, val light: Long, val dark: Long) {
    Walk("步行", 0xFF7C8585, 0xFFABB6B8),
    Bike("骑行", 0xFF147858, 0xFF72C9A5),
    Rail("轨道", 0xFF4268BA, 0xFF92B0FC),
    Taxi("打车", 0xFFB86110, 0xFFF3AC5F);

    fun color(darkTheme: Boolean) = Color(if (darkTheme) dark else light)
}

internal val TravelMode.routeMode: RouteMode
    get() =
        when (this) {
            TravelMode.Walk,
            TravelMode.Transfer -> RouteMode.Walk
            TravelMode.Ride -> RouteMode.Bike
            TravelMode.Rail -> RouteMode.Rail
        }

/** Read-only route geometry and duration for the map, proportion bar, and detail timeline. */
internal data class VisualLeg(
    val mode: RouteMode,
    val from: Place,
    val to: Place,
    val points: List<GeoPoint>,
    val minutes: Double,
    val journeyLeg: JourneyLeg? = null,
    val schematic: Boolean = false,
)

internal fun Journey.visualLegs(): List<VisualLeg> {
    val firstRail = legs.indexOfFirst { it.mode == TravelMode.Rail }
    return legs.mapIndexed { index, leg ->
        VisualLeg(
            leg.mode.routeMode,
            leg.from,
            leg.to,
            leg.path.points,
            leg.estimatedMinutes(rentalTiming.pace) +
                (if (leg.renewAfter) 2 else 0) +
                (if (fare > 0 && index == firstRail) 7 else 0) +
                (if (leg.mode == TravelMode.Transfer) 4 else 0),
            leg,
        )
    }
}

internal fun MixedOption.visualLegs(): List<VisualLeg> {
    val rentalLegs = journey?.visualLegs().orEmpty()
    val segment = taxi ?: return rentalLegs
    val taxiLeg =
        VisualLeg(
            RouteMode.Taxi,
            segment.pickup,
            segment.dropoff,
            road?.drive?.points ?: listOf(segment.pickup.point, segment.dropoff.point),
            quote?.let { it.driveSeconds / 60.0 + 5 } ?: 0.0,
            schematic = unconnectedTaxi,
        )
    val access =
        connection?.let {
            VisualLeg(
                RouteMode.Walk,
                it.from,
                it.to,
                it.path.points,
                it.estimatedMinutes(RidePace.Standard),
                it,
            )
        } ?: return listOf(taxiLeg)
    // Present the existing borrow/return allowance as time on the adjacent public bike leg.
    val adjacentRide =
        if (template == TaxiTemplate.RideFirst) rentalLegs.indexOfLast { it.mode == RouteMode.Bike }
        else rentalLegs.indexOfFirst { it.mode == RouteMode.Bike }
    val withDockTime =
        rentalLegs.mapIndexed { index, leg ->
            if (index == adjacentRide) leg.copy(minutes = leg.minutes + 2) else leg
        }
    return if (template == TaxiTemplate.RideFirst) withDockTime + access + taxiLeg
    else listOf(taxiLeg, access) + withDockTime
}

internal data class RouteBarSlice(val mode: RouteMode, val fraction: Float)

internal fun routeBarSlices(legs: List<VisualLeg>): List<RouteBarSlice> =
    legs.zip(durationProgressWeights(legs.map { it.minutes }, .015f)) { leg, fraction ->
        RouteBarSlice(leg.mode, fraction)
    }

internal fun routeBarLength(minutes: Int, longest: Int): Float =
    if (longest <= 0) 0f else (minutes.toFloat() / longest).coerceIn(.18f, 1f)

internal data class MixedOptionKey(
    val template: TaxiTemplate,
    val fare: Int?,
    val segment: TaxiSegment?,
)

internal fun MixedOption.visualKey() = MixedOptionKey(template, journey?.fare, taxi)

internal fun VisualLeg.bounds(): GeoBounds =
    GeoBounds.enclosing(points + listOf(from.point, to.point))

private fun wholeYuan(nonnegativeCents: Long): Long = (nonnegativeCents + 50) / 100

internal fun fareLabel(price: PriceRange): String {
    if (price.high == 0) return "免费"
    val low = wholeYuan(price.low.toLong())
    val high = wholeYuan(price.high.toLong())
    return if (low == high) "¥$low" else "¥$low–$high"
}

internal fun fareDeltaLabel(cents: Int): String? {
    val magnitude = wholeYuan(kotlin.math.abs(cents.toLong()))
    if (magnitude == 0L) return null
    return "${if (cents > 0) "+" else "−"}¥$magnitude"
}
