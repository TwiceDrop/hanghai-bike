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
        val raw =
            """{"status":"1","route":{"taxi_cost":"24.68","paths":[{"distance":"5467","duration":"680"}]}}"""
        assertEquals(DriveEstimate(5467, 680, 2468), parseDriving(raw))
        assertEquals(DriveEstimate(5467, 680, null), parseDriving(raw.replace("\"24.68\"", "[]")))
        val local =
            MixedOption(TaxiTemplate.Direct, null, segment, TaxiTariff().quote(segment, now))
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
        val option =
            MixedOption(TaxiTemplate.Direct, null, segment, TaxiTariff().quote(segment, now))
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
