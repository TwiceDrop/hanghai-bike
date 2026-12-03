package cn.hanghai.bike

import java.io.IOException
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MixedTaxiTest {
    private val now = ZonedDateTime.parse("2026-01-07T12:00:00+08:00[Asia/Shanghai]")

    private fun point(m: Int) = GeoPoint(120.0 + m / METRES_PER_LON, 30.3)

    private fun station(m: Int) =
        Station("hz:$m", "站$m", "杭州", point(m), null, false, "", "", false)

    private val stations = (0..10000 step 100).map(::station)

    private fun journey(a: Place, b: Place, timing: RentalTiming, avoided: Set<String>): Journey {
        check(a.stationId !in avoided && b.stationId !in avoided)
        val d = a.point.distanceTo(b.point)
        return Journey(
            a,
            b,
            stations.first { it.id == b.stationId },
            listOf(JourneyLeg(a, b, TravelMode.Ride, RidePath(listOf(a.point, b.point), d), "杭州")),
            rentalTiming = timing,
        )
    }

    private fun candidates(
        m: Int,
        policy: TaxiPolicy = TaxiPolicy(),
        docks: List<Station> = stations,
        connected: Boolean = true,
        timing: RentalTiming = RentalTiming(),
        avoided: Set<String> = emptySet(),
        baseline: Boolean = true,
    ): List<MixedOption> {
        val a = station(0).asPlace()
        val b = station(m).asPlace()
        val planner =
            MixedTaxiPlanner(
                docks,
                ::journey,
                { p -> listOf(p.copy(lat = p.lat + .00025)) },
                { x, y -> if (connected) RidePath(listOf(x, y), x.distanceTo(y)) else null },
                ::testRoads,
            )
        val bike = if (baseline) journey(a, b, timing, avoided) else null
        return listOfNotNull(bike?.let { MixedOption(TaxiTemplate.Baseline, it) }) +
            planner.options(a, b, bike, timing, avoided, policy, now)
    }

    private fun testRoads(a: GeoPoint, b: GeoPoint): List<DriveEstimate> {
        val corner = GeoPoint((a.lon + b.lon) * .5, a.lat + .004)
        val points = listOf(a, corner, b)
        return listOf(
            DriveEstimate(
                points.zipWithNext().sumOf { (start, end) -> start.distanceTo(end) }.toInt(),
                420,
                null,
                points,
                "最快",
                offline = true,
            )
        )
    }

    private fun MixedOption.withPrice(price: PriceRange, seconds: Int): MixedOption {
        val route = requireNotNull(road)
        return copy(
            roads =
                listOf(route.copy(quote = route.quote.copy(price = price, driveSeconds = seconds)))
        )
    }

    @Test
    fun selectingAnAlternativeChangesDistancePriceAndMapTogether() {
        val base = candidates(4000).first { it.template == TaxiTemplate.Direct }
        val initial = requireNotNull(base.road)
        val estimate =
            initial.drive.copy(
                metres = 8000,
                seconds = 650,
                points =
                    initial.drive.points.mapIndexed { i, p ->
                        if (i == 1) p.copy(lat = p.lat + .015) else p
                    },
                title = "备选道路 2",
            )
        val withAlternatives = base.copy(roads = listOf(initial, TaxiTariff().road(estimate, now)))
        val selected = withAlternatives.copy(roadIndex = 1)
        assertEquals(withAlternatives.visualKey(), selected.visualKey())
        assertEquals(8000, selected.quote!!.metres)
        assertTrue(selected.price.midpoint > base.price.midpoint)
        assertTrue(selected.minutes > base.minutes)
        assertEquals(estimate.points, selected.visualLegs().single().points)
        val disconnected = base.copy(roads = emptyList())
        assertTrue(disconnected.visualLegs().single().schematic)
        assertNull(disconnected.quote)
        assertTrue(
            rankedMixed(listOf(disconnected, selected), TaxiOrder.Money, true).all {
                it !== disconnected
            }
        )
    }

    @Test
    fun displayRoundingAndFocusOrderStayIndependentOfQuoteRanking() {
        assertEquals("¥29–56", fareLabel(PriceRange(2931, 5582)))
        assertEquals("¥13", fareLabel(PriceRange(1250, 1301)))
        assertEquals("免费", fareLabel(PriceRange(0, 0)))
        assertEquals("+¥43", fareDeltaLabel(4256))
        assertEquals("−¥43", fareDeltaLabel(-4250))
        assertNull(fareDeltaLabel(49))
        val original = candidates(4000).map(MixedOption::visualKey)
        val added = candidates(5000).map(MixedOption::visualKey).first { it !in original }
        assertEquals(original + added, focusOrder(original, listOf(added) + original.reversed()))
    }

    @Test
    fun displaySegmentsPreserveTaxiOrderAndScaleTimeBars() {
        val options = candidates(4000)
        val direct = options.first { it.template == TaxiTemplate.Direct }
        val first = options.first { it.template == TaxiTemplate.RideFirst }
        val last = options.first { it.template == TaxiTemplate.RideLast }
        assertEquals(listOf(RouteMode.Taxi), direct.visualLegs().map { it.mode })
        assertEquals(direct.taxi!!.pickup.point, direct.visualLegs().single().points.first())
        assertEquals(
            listOf(RouteMode.Walk, RouteMode.Taxi),
            first.visualLegs().takeLast(2).map { it.mode },
        )
        assertEquals(
            listOf(RouteMode.Taxi, RouteMode.Walk),
            last.visualLegs().take(2).map { it.mode },
        )
        for (option in listOf(first, last)) {
            val legs = option.visualLegs()
            assertEquals(1, legs.count { it.mode == RouteMode.Taxi })
            assertTrue(legs.zipWithNext().all { (a, b) -> a.to.point == b.from.point })
            val slices = routeBarSlices(legs)
            assertEquals(1f, slices.sumOf { it.fraction.toDouble() }.toFloat(), .001f)
            assertEquals(legs.map { it.mode }, slices.map { it.mode })
            assertTrue(slices.all { it.fraction > 0 })
        }
        assertEquals(.18f, routeBarLength(1, 100), .001f)
        assertEquals(.5f, routeBarLength(30, 60), .001f)
        assertEquals(1f, routeBarLength(60, 60), .001f)
        assertEquals(0f, routeBarLength(0, 0), .001f)
    }

    @Test
    fun shortTripStaysOnBikeUnlessRequestedOrUnavailable() {
        assertEquals(listOf(TaxiTemplate.Baseline), candidates(900).map { it.template })
        assertTrue(
            candidates(900, TaxiPolicy(lessCycling = true)).any {
                it.template == TaxiTemplate.Direct
            }
        )
        assertTrue(
            candidates(900, TaxiPolicy(shortMetres = 500)).any {
                it.template == TaxiTemplate.Direct
            }
        )
        assertEquals(
            listOf(TaxiTemplate.Direct),
            candidates(900, docks = emptyList(), baseline = false).map { it.template },
        )
        val zero = station(0).asPlace()
        assertTrue(
            MixedTaxiPlanner(emptyList(), ::journey, { emptyList() }, { _, _ -> null }, ::testRoads)
                .options(zero, zero, null, RentalTiming(), emptySet(), TaxiPolicy(), now)
                .isEmpty()
        )
    }

    @Test
    fun mediumAndLongTripsKeepFourTemplatesAndAccountForTheEntireTrip() {
        for (distance in listOf(3000, 9000)) {
            val options = candidates(distance)
            val base = options.first()
            assertEquals(TaxiTemplate.entries.toSet(), options.map { it.template }.toSet())
            for (option in options.drop(1)) {
                val diff = option.relativeTo(base)
                assertEquals(option.price.midpoint, diff.cents)
                assertEquals(base.minutes - option.minutes, diff.minutesSaved)
                assertEquals(distance - option.rideMetres, diff.metresSaved, .01)
                assertEquals(FareBasis.Local, option.quote!!.basis)
                assertTrue(option.minutes >= 5 + option.quote.driveSeconds / 60)
                assertTrue(option.price.low <= option.price.high)
                if (option.template == TaxiTemplate.RideFirst) {
                    assertEquals(option.journey!!.returnStation.asPlace(), option.connection!!.from)
                    assertEquals(option.connection.to, option.taxi!!.pickup)
                    assertEquals(base.journey!!.destination, option.taxi.dropoff)
                } else if (option.template == TaxiTemplate.RideLast) {
                    assertEquals(option.taxi!!.dropoff, option.connection!!.from)
                    assertEquals(option.connection.to, option.journey!!.legs.first().from)
                }
            }
        }
    }

    @Test
    fun changingThresholdsPaceAndWalkConnectivityChangesOptions() {
        assertEquals(1, candidates(2000, TaxiPolicy(2500, 5000)).size)
        val short = candidates(9000, TaxiPolicy(500, 1500))
        val long = candidates(9000, TaxiPolicy(500, 5000))
        assertTrue(short.maxOf { if (it.taxi == null) 0.0 else it.rideMetres } <= 1500)
        assertTrue(long.any { it.taxi != null && it.rideMetres > 1500 })
        assertEquals(
            setOf(TaxiTemplate.Baseline, TaxiTemplate.Direct),
            candidates(3000, connected = false).map { it.template }.toSet(),
        )
        assertTrue(
            candidates(3000, timing = RentalTiming(pace = RidePace.Fast)).first().minutes <
                candidates(3000, timing = RentalTiming(pace = RidePace.Relaxed)).first().minutes
        )
    }

    @Test
    fun sortByMoneyTimeOrGeneralizedCostAndFilterUnverified() {
        val options = candidates(9000)
        val bike = options.first()
        val taxi = options.first { it.template == TaxiTemplate.Direct }
        val pricy = taxi.withPrice(PriceRange(7000, 8000), 120)
        val balanced =
            options
                .first { it.template == TaxiTemplate.RideFirst }
                .let { it.withPrice(PriceRange(400, 600), 180) }
        val values = listOf(pricy, bike, balanced)
        assertEquals(bike, rankedMixed(values, TaxiOrder.Money, false).first())
        assertEquals(pricy, rankedMixed(values, TaxiOrder.Time, false).first())
        assertEquals(balanced, rankedMixed(values, TaxiOrder.Balanced, false).first())
        val leg = bike.journey!!.legs.first()
        val unverified =
            bike.copy(
                journey =
                    bike.journey.copy(
                        legs = listOf(leg.copy(path = leg.path.copy(straightLine = true)))
                    )
            )
        assertFalse(rankedMixed(values + unverified, TaxiOrder.Time, true).contains(unverified))
        assertTrue(PriceRange(1000, 2000).closeTo(PriceRange(1400, 2200)))
        assertFalse(PriceRange(1000, 1400).closeTo(PriceRange(1380, 1600)))
    }

    @Test
    fun localFareAndDrivingMileageUseDifferentEvidence() {
        val tariff = TaxiTariff()
        assertEquals(1300, tariff.price(3000, 600, now))
        assertEquals(1550, tariff.price(4000, 600, now))
        assertTrue(tariff.price(3000, 1200, now) > 1300)
        assertTrue(
            tariff.price(3000, 600, now.withHour(23)) > tariff.price(3000, 600, now.withHour(8))
        )
        val driving = DriveEstimate(7500, 1200, null, listOf(point(0), point(3000)), "驾车")
        val roadOnly = tariff.road(driving, now).quote
        assertEquals(7500, roadOnly.metres)
        assertEquals(FareBasis.Driving, roadOnly.basis)
        val platform = tariff.road(driving.copy(taxiCents = 2345), now).quote
        assertEquals(FareBasis.Platform, platform.basis)
        assertTrue(2345 in platform.price.low..platform.price.high)
        val longer = tariff.road(driving.copy(metres = 11000, offline = true), now).quote
        assertTrue(longer.price.midpoint > roadOnly.price.midpoint)
        assertEquals(FareBasis.Local, longer.basis)
    }

    @Test
    fun keylessOfflineErrorAndCacheRefresh() = runBlocking {
        val options = candidates(9000).filter { it.taxi != null }
        assertEquals(
            options,
            TaxiEstimates("", { _, _ -> error("unexpected HTTP") }).enhance(options, now, false),
        )
        assertEquals(
            options,
            TaxiEstimates("test", { _, _ -> throw IOException() }, { 10L })
                .enhance(options, now, false),
        )
        val count = AtomicInteger()
        val inflight = AtomicInteger()
        val peak = AtomicInteger()
        var ms = 1000L
        val client =
            TaxiEstimates(
                "test",
                { segment, _ ->
                    peak.accumulateAndGet(inflight.incrementAndGet(), ::maxOf)
                    Thread.sleep(15)
                    count.incrementAndGet()
                    inflight.decrementAndGet()
                    listOf(
                        DriveEstimate(
                            4900,
                            600,
                            1800,
                            listOf(segment.pickup.point, segment.dropoff.point),
                            "高德方案 1",
                        )
                    )
                },
                { ms },
            )
        assertTrue(
            client.enhance(options, now, false).all { it.quote!!.basis == FareBasis.Platform }
        )
        val first = count.get()
        assertTrue(first in 3..5)
        assertTrue(peak.get() <= 2)
        client.enhance(options, now, false)
        assertEquals(first, count.get())
        client.enhance(options, now, true)
        assertEquals(first * 2, count.get())
        ms += 310000
        client.enhance(options, now, false)
        assertEquals(first * 3, count.get())
    }
}
