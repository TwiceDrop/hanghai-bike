package cn.hanghai.bike

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineJourneyTest {
    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun localNamesAndApproximateQueries() = runBlocking {
        val map = CityMap.open(context)
        val near = GeoPoint(120.14, 30.24)
        suspend fun expect(query: String, city: String, name: String) {
            val results = map.search(query, near, city)
            assertTrue(
                "$query: ${results.take(5)}",
                results.any { name in it.place.name && it.city == city },
            )
        }
        assertTrue(
            map.search("h", near, "海宁").let { it.isNotEmpty() && it.all { r -> r.city == "海宁" } }
        )
        assertTrue(map.search("杭", near, "杭州").any { "杭" in it.place.name })
        expect("灵隐寺", "杭州", "灵隐寺")
        expect("ling yin si", "杭州", "灵隐寺")
        expect("lys", "杭州", "灵隐寺")
        expect("灵隐伺", "杭州", "灵隐寺")
        expect("断桥残", "杭州", "断桥残雪")
        expect("千岛湖", "杭州", "千岛湖")
        expect("yanguan", "海宁", "盐官")
        expect("7437", "杭州", "南大街南")
        assertTrue(map.search("xyznoexist987654321", near, "全部").isEmpty())
    }

    @Test
    fun crossCityHandoffUsesEachRidesOwnStations() {
        val catalog = Catalog.load(context.assets)
        val planner =
            JourneyPlanner(
                catalog,
                Planner(catalog, RoadNetwork.load(context)),
                WalkNetwork.load(context),
            )
        val start = Place(GeoPoint(120.2950, 30.4244), "起点")
        val end = Place(GeoPoint(120.3880, 30.4428), "终点")
        val route = planner.plan(start, end)
        assertEquals(start.point, route.legs.first().path.points.first())
        assertEquals(end.point, route.legs.last().path.points.last())
        assertEquals(TravelMode.Walk, route.legs.first().mode)
        assertEquals(TravelMode.Walk, route.legs.last().mode)
        assertTrue(route.legs.any { it.mode == TravelMode.Ride })
        assertTrue(route.legs.any { it.mode == TravelMode.Transfer })
        assertTrue(route.walkMetres > 0 && route.walkMetres < route.metres)
        for ((a, b) in route.legs.zipWithNext()) assertEquals(a.to.point, b.from.point)
        val rides = route.legs.filter { it.mode == TravelMode.Ride }
        assertEquals(2, rides.size)
        val transfer = route.legs.single { it.mode == TravelMode.Transfer }
        assertEquals(transfer.from, rides[0].to)
        assertEquals(transfer.to, rides[1].from)
        for (ride in rides) {
            assertNotNull(ride.from.stationId)
            assertNotNull(ride.to.stationId)
            val uri = amapRideIntent(ride).data!!
            assertEquals(ride.from.name, uri.getQueryParameter("sname"))
            assertEquals(ride.to.name, uri.getQueryParameter("dname"))
        }
    }

    @Test
    fun overviewCountsEveryActiveStationAndSkipsStreetQueries() {
        val catalog = Catalog.load(context.assets)
        val overview = StationOverview(catalog.stations)
        val markers = overview.visible(overview.bounds, 16_000.0)
        assertEquals(catalog.stations.count { !it.inactive }, markers.sumOf { it.count })
        assertTrue("Full extent drew ${markers.size} markers", markers.size < 100)
        assertNull(LayerKey.forStreetView(markers.first().centre, 120_000.0, .65))
        assertNotNull(LayerKey.forStreetView(markers.first().centre, 1000.0, .65))
        val display = overview.markers(overview.bounds, 450.0)
        assertEquals(overview.active.size, display.sumOf { it.count })
        for ((i, marker) in display.withIndex()) {
            for (other in display.drop(i + 1)) assertTrue(
                marker.centre.distanceTo(other.centre) >= 32 * 450.0
            )
        }
        val allIds = overview.visible(overview.bounds, 0.0).flatMap { it.members }.map { it.id }
        assertEquals(overview.active.map(Station::id).toSet(), allIds.toSet())
        assertEquals(overview.active.size, allIds.size)
    }

    @Test
    fun remoteDestinationStillHasAnActiveReturnStation() {
        val catalog = Catalog.load(context.assets)
        val planner =
            JourneyPlanner(
                catalog,
                Planner(catalog, RoadNetwork.load(context)),
                WalkNetwork.load(context),
            )
        val end = Place(GeoPoint(119.02, 29.60), "千岛湖附近")
        val nearest =
            catalog.stations.filterNot(Station::inactive).minBy { it.point.distanceTo(end.point) }
        val route = planner.plan(catalog.transfer.second.asPlace(), end)
        assertEquals(nearest.id, route.returnStation.id)
        assertTrue(route.returnStation.point.distanceTo(end.point) > 12_000)
        assertTrue(route.hasEstimates)
        assertEquals(nearest.id, route.legs.last().from.stationId)
        assertTrue(route.legs.last().path.straightLine)
        assertEquals(end, route.legs.last().to)
        assertEquals(nearest.id, route.legs.last { it.mode == TravelMode.Ride }.to.stationId)
        assertEquals(nearest.id, planner.plan(end, end).returnStation.id)
    }

    @Test
    fun amapBikeUriUsesCorrectDatumAndEncodesNames() {
        val from = Place(GeoPoint(120.2950, 30.4244), "借车 A&B", "hz:1")
        val to = Place(GeoPoint(120.3880, 30.4428), "还车#2 + 西", "hz:2")
        val ride =
            JourneyLeg(from, to, TravelMode.Ride, RidePath(listOf(from.point, to.point), 1000.0))
        val intent = amapRideIntent(ride)
        val uri = intent.data!!
        assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
        assertEquals("com.autonavi.minimap", intent.`package`)
        assertEquals("amapuri", uri.scheme)
        assertEquals("route", uri.host)
        assertEquals("/plan/", uri.path)
        assertEquals("3", uri.getQueryParameter("t"))
        assertEquals("bike", uri.getQueryParameter("rideType"))
        assertEquals("1", uri.getQueryParameter("dev"))
        assertEquals(from.name, uri.getQueryParameter("sname"))
        assertEquals(to.name, uri.getQueryParameter("dname"))
        assertEquals(from.point.lon, uri.getQueryParameter("slon")!!.toDouble(), 1e-6)
        assertEquals(from.point.lat, uri.getQueryParameter("slat")!!.toDouble(), 1e-6)
        assertEquals(to.point.lon, uri.getQueryParameter("dlon")!!.toDouble(), 1e-6)
        assertEquals(to.point.lat, uri.getQueryParameter("dlat")!!.toDouble(), 1e-6)
        for (mode in listOf(TravelMode.Walk, TravelMode.Transfer)) {
            assertThrows(IllegalArgumentException::class.java) {
                amapRideIntent(ride.copy(mode = mode))
            }
        }
        val unavailable =
            object : android.content.ContextWrapper(context) {
                override fun startActivity(intent: android.content.Intent) {
                    throw android.content.ActivityNotFoundException()
                }
            }
        assertNotNull(openAmapRide(unavailable, ride))
    }
}
