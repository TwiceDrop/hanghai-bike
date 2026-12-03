package cn.hanghai.bike

import androidx.test.platform.app.InstrumentationRegistry
import java.time.ZonedDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class TaxiIntegrationTest {
    private val now = ZonedDateTime.parse("2026-01-07T12:00+08:00")

    @Test
    fun realHangzhouStationsAndWalkingGraphConnectBothRentalTemplates() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val home = StationDataAccess.get(context).loadHome()
        val snapshot = home.stations.snapshots.value
        val data = home.forStations(snapshot)
        val a = snapshot.catalog.byId.getValue("hz:1773").asPlace()
        val b = snapshot.catalog.byId.getValue("hz:5453").asPlace()
        val base = data.planner.plan(a, b)
        val candidates =
            data.mixedPlanner.options(a, b, base, RentalTiming(), emptySet(), TaxiPolicy(), now)
        assertEquals(
            setOf(TaxiTemplate.Direct, TaxiTemplate.RideFirst, TaxiTemplate.RideLast),
            candidates.map { it.template }.toSet(),
        )
        val direct = candidates.single { it.template == TaxiTemplate.Direct }
        assertTrue(
            "Separate motor routes: ${direct.roads.map { it.drive.title }}",
            direct.roads.size in 2..3,
        )
        for (option in candidates) {
            for (road in option.roads) {
                val traced = road.drive.points.zipWithNext().sumOf { (a, b) -> a.distanceTo(b) }
                assertTrue(road.drive.points.size > 2)
                assertEquals(traced, road.quote.metres.toDouble(), 1.0)
                assertEquals(FareBasis.Local, road.quote.basis)
            }
        }
        for (option in candidates.filter { it.connection != null }) {
            val leg = requireNotNull(option.connection)
            assertFalse(leg.path.straightLine)
            assertNotNull(home.walks.path(leg.from.point, leg.to.point, 600.0))
            for (ride in option.journey!!.legs.filter { it.mode == TravelMode.Ride }) {
                val from = snapshot.catalog.byId.getValue(ride.from.stationId!!)
                val to = snapshot.catalog.byId.getValue(ride.to.stationId!!)
                assertFalse(from.inactive || to.inactive)
                assertEquals(from.city, to.city)
            }
        }
    }

    @Test
    fun realAndroidJsonCoordinateConversionAndNetworkFallback() = runBlocking {
        val a = Place(GeoPoint(120.16, 30.25), "起点")
        val b = Place(GeoPoint(120.20, 30.25), "终点")
        val segment = TaxiSegment(a, b)
        val url = drivingUrl(segment, "not-a-service-key")
        assertEquals("restapi.amap.com", url.host)
        assertEquals("/v3/direction/driving", url.path)
        val origin = android.net.Uri.parse(url.toExternalForm()).getQueryParameter("origin")!!
        assertTrue(parseMapPlace(origin)!!.point.distanceTo(a.point) < .3)
        assertTrue(taxiAddresses(segment).contains(origin))
        assertTrue(taxiAddresses(segment).contains("下车：终点"))
        fun line(vararg points: GeoPoint) =
            points.joinToString(";") { point -> point.forAmap().let { "${it.lon},${it.lat}" } }
        val direct = line(a.point, b.point)
        val corner = a.point.copy(lat = 30.265)
        val firstStep = line(a.point, corner)
        val secondStep = line(corner, b.point)
        val raw =
            """{"status":"1","route":{"taxi_cost":"24.68","paths":[
            {"distance":"3900","duration":"680","steps":[{"polyline":"$direct"}]},
            {"distance":"5567","duration":"850","steps":[{"polyline":"$firstStep"},{"polyline":"$secondStep"}]},
            {"distance":"3900","duration":"680","steps":[{"polyline":"$direct"}]},
            {"distance":"6000","duration":"880","steps":[{"polyline":"$firstStep"},{"polyline":"x,30.22"}]}
        ]}}"""
        val parsed = parseDriving(raw)
        assertEquals("5", android.net.Uri.parse(url.toExternalForm()).getQueryParameter("strategy"))
        assertEquals(2, parsed.size)
        assertEquals(2468, parsed[0].taxiCents)
        assertEquals(3900, parsed[0].metres)
        assertEquals(850, parsed[1].seconds)
        assertEquals(5567, parsed[1].metres)
        assertNull(parsed[1].taxiCents)
        assertEquals(3, parsed[1].points.size)
        assertTrue(parsed[1].points[1].distanceTo(corner) < 1.0)
        val local =
            MixedOption(
                TaxiTemplate.Direct,
                null,
                segment,
                listOf(
                    TaxiTariff().road(parsed.first().copy(taxiCents = null, offline = true), now)
                ),
            )
        for (bad in
            listOf(
                "not JSON",
                """{"status":"0","infocode":"10001"}""",
                """{"status":"1","route":{"paths":[]}}""",
            )) {
            val client = TaxiEstimates("test", { _, _ -> parseDriving(bad) })
            assertEquals(listOf(local), client.enhance(listOf(local), now, false))
        }
    }

    @Test
    fun cancelledOrSupersededQuoteCannotReplaceCurrentSnapshot() = runBlocking {
        val old = StationRevision("a", 0)
        val current = old.copy(version = 1)
        var live = old
        val v0 = HomePlanResults(old) { live }
        val v1 = HomePlanResults(current) { live }
        val segment =
            TaxiSegment(Place(GeoPoint(120.1, 30.2), "上"), Place(GeoPoint(120.2, 30.2), "下"))
        val option = MixedOption(TaxiTemplate.Direct, null, segment)
        val delayed = CompletableDeferred<Unit>()
        val retired =
            launch(start = CoroutineStart.UNDISPATCHED) {
                withContext(NonCancellable) { delayed.await() }
                v0.publishTaxi(listOf(option))
            }
        live = current
        retired.cancel()
        assertTrue(v1.publishTaxi(listOf(option)))
        delayed.complete(Unit)
        retired.join()
        assertTrue(retired.isCancelled)
        assertNull(v0.taxiOptions)
        assertFalse(v0.publishTaxi(emptyList()))
        assertEquals(listOf(option), v1.taxiOptions)
    }
}
