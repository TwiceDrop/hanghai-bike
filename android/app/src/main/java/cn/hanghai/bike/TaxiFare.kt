package cn.hanghai.bike

import java.time.ZonedDateTime
import kotlin.math.ceil
import kotlin.math.roundToInt

internal data class TaxiPolicy(
    val shortMetres: Int = 1000,
    val longMetres: Int = 5000,
    val lessCycling: Boolean = false,
) {
    init {
        require(shortMetres in 0..3000 && longMetres in 1000..15000 && shortMetres < longMetres)
    }
}

internal enum class TaxiOrder(val label: String) {
    Money("最省钱"),
    Time("最省时"),
    Balanced("省力均衡"),
}

internal enum class TaxiTemplate(val title: String) {
    Baseline("步骑 / 轨道"),
    Direct("直接打车"),
    RideFirst("先骑后打"),
    RideLast("先打后骑"),
}

internal data class TaxiSegment(val pickup: Place, val dropoff: Place)

internal data class DriveEstimate(
    val metres: Int,
    val seconds: Int,
    val taxiCents: Int?,
    val points: List<GeoPoint>,
    val title: String,
    val offline: Boolean = false,
)

internal data class TaxiRoad(val drive: DriveEstimate, val quote: TaxiQuote)

internal data class PriceRange(val low: Int, val high: Int) {
    init {
        require(low >= 0 && high >= low)
    }

    val midpoint
        get() = low + (high - low) / 2

    fun closeTo(other: PriceRange): Boolean {
        val intersection = minOf(high, other.high) - maxOf(low, other.low)
        return intersection >= 0 && intersection * 2 >= minOf(high - low, other.high - other.low)
    }
}

internal enum class FareBasis(val label: String) {
    Local("离线按本地路网估算 · 杭州费率参考区间"),
    Driving("本地费率参考区间 · 高德驾车里程与耗时"),
    Platform("高德参考估值的 90%–115% · 非订单报价"),
}

internal data class TaxiQuote(
    val price: PriceRange,
    val metres: Int,
    val driveSeconds: Int,
    val basis: FareBasis,
)

// Hangzhou urban fare scenario. Beyond the included time, only excess slow travel is charged.
// The multipliers model uncertainty between products, not a particular operator's tariff.
internal data class TaxiTariff(
    val startCents: Int = 1300,
    val includedMetres: Int = 3000,
    val includedMinutes: Int = 10,
    val centsPerKm: Int = 250,
    val slowCentsPerMinute: Int = 50,
    val nightPercent: Int = 130,
    val peakPercent: Int = 115,
) {
    fun price(metres: Int, seconds: Int, now: ZonedDateTime): Int {
        val rush = now.dayOfWeek.value <= 5 && (now.hour in 7..9 || now.hour in 17..19)
        val percent =
            when {
                now.hour >= 23 || now.hour < 5 -> nightPercent
                rush -> peakPercent
                else -> 100
            }
        val extraMetres = (metres - includedMetres).coerceAtLeast(0)
        val slowMinutes =
            (seconds / 60.0 - includedMinutes - extraMetres / 500.0).coerceAtLeast(0.0)
        return ((startCents +
                extraMetres * centsPerKm / 1000.0 +
                slowMinutes * slowCentsPerMinute) * percent / 100)
            .roundToInt()
    }

    fun road(drive: DriveEstimate, now: ZonedDateTime): TaxiRoad {
        val cost = drive.taxiCents
        val basis =
            when {
                cost != null -> FareBasis.Platform
                drive.offline -> FareBasis.Local
                else -> FareBasis.Driving
            }
        val price = cost ?: price(drive.metres, drive.seconds, now)
        // Every alternative uses its own road distance and time. The range represents
        // fare uncertainty rather than an invented mileage range.
        return TaxiRoad(
            drive,
            TaxiQuote(
                PriceRange((price * .90).roundToInt(), (price * 1.15).roundToInt()),
                drive.metres,
                drive.seconds,
                basis,
            ),
        )
    }
}

internal data class MixedOption(
    val template: TaxiTemplate,
    val journey: Journey?,
    val taxi: TaxiSegment? = null,
    val roads: List<TaxiRoad> = emptyList(),
    val connection: JourneyLeg? = null,
    val roadIndex: Int = 0,
) {
    init {
        require((template == TaxiTemplate.Baseline) == (taxi == null))
        require(taxi != null || roads.isEmpty())
        require(roadIndex in 0..roads.lastIndex.coerceAtLeast(0))
        require(template != TaxiTemplate.Baseline || journey != null)
        require(
            template !in listOf(TaxiTemplate.RideFirst, TaxiTemplate.RideLast) ||
                (journey != null && connection != null)
        )
    }

    val road = roads.getOrNull(roadIndex)
    val quote = road?.quote
    val unconnectedTaxi = taxi != null && road == null

    val rideMetres =
        journey
            ?.legs
            .orEmpty()
            .filter { it.mode == TravelMode.Ride }
            .sumOf { it.path.planningMetres() }
    val walkMetres = (journey?.walkMetres ?: 0.0) + (connection?.path?.planningMetres() ?: 0.0)
    val estimatedAccess =
        journey?.hasEstimates == true ||
            (journey?.legs.orEmpty() + listOfNotNull(connection)).any { leg ->
                val points = leg.path.points
                leg.mode == TravelMode.Walk &&
                    (leg.path.straightLine ||
                        (points.size > 2 &&
                            (points.first().distanceTo(points[1]) > 40 ||
                                points.last().distanceTo(points[points.lastIndex - 1]) > 40)))
            }
    val price = quote?.price ?: PriceRange((journey?.fare ?: 0) * 100, (journey?.fare ?: 0) * 100)
    // Five minutes for dispatch/pickup, two minutes to borrow and return on hybrid rentals.
    val minutes =
        ceil(
                (journey?.travelMinutes ?: 0.0) +
                    (connection?.path?.planningMetres() ?: 0.0) / WALK_METRES_PER_MINUTE +
                    if (quote == null) 0.0
                    else 5 + quote.driveSeconds / 60.0 + if (journey == null) 0 else 2
            )
            .toInt()
}

internal fun rankedMixed(
    options: List<MixedOption>,
    order: TaxiOrder,
    verifiedOnly: Boolean,
): List<MixedOption> {
    val eligible =
        if (verifiedOnly) options.filterNot { it.estimatedAccess || it.unconnectedTaxi }
        else options
    val comparator =
        when (order) {
            TaxiOrder.Money -> compareBy<MixedOption> { it.price.midpoint }.thenBy { it.minutes }
            TaxiOrder.Time -> compareBy<MixedOption> { it.minutes }.thenBy { it.price.midpoint }
            TaxiOrder.Balanced ->
                compareBy<MixedOption> {
                    // Generalized cost in cents: 36 yuan/hour, extra effort for cycling and
                    // walking.
                    it.price.midpoint + it.minutes * 60 + it.rideMetres * .18 + it.walkMetres * .35
                }
        }
    return eligible.sortedWith(
        compareBy<MixedOption> { it.unconnectedTaxi }
            .then(comparator)
            .thenBy { it.estimatedAccess }
            .thenBy { it.template.ordinal }
    )
}

internal data class TripDifference(val cents: Int, val minutesSaved: Int, val metresSaved: Double)

internal fun MixedOption.relativeTo(base: MixedOption) =
    TripDifference(
        price.midpoint - base.price.midpoint,
        base.minutes - minutes,
        base.rideMetres - rideMetres,
    )
