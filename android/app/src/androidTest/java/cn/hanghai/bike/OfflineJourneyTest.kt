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
        val close =
            planner.plan(start, start.copy(name = "附近", point = GeoPoint(120.29501, 30.42441)))
        assertEquals(TravelMode.Walk, close.legs.single().mode)
        assertEquals("2", amapRouteIntent(close.legs.single()).data!!.getQueryParameter("t"))
        assertTrue(planner.plan(end, end).legs.isEmpty())
        for (ride in rides) {
            assertNotNull(ride.from.stationId)
            assertNotNull(ride.to.stationId)
            val uri = amapRouteIntent(ride).data!!
            assertEquals(ride.from.name, uri.getQueryParameter("sname"))
            assertEquals(ride.to.name, uri.getQueryParameter("dname"))
        }
    }

    @Test
    fun changanRideUsesTheOutsideOfTheCollegeAndEndsAtTheServiceCentre() {
        val catalog = Catalog.load(context.assets)
        val roads = RoadNetwork.load(context)
        val planner = JourneyPlanner(catalog, Planner(catalog, roads), WalkNetwork.load(context))
        val start = catalog.byId.getValue("hn:500002538").asPlace()
        val end = catalog.byId.getValue("hn:200024339").asPlace()
        val inside = Place(GeoPoint(120.4345, 30.4292), "东方学院校内")
        assertTrue(roads.campuses.contains(inside.point))
        assertTrue(roads.campuses.blocks(start.point, end.point))
        fun checkOutdoor(journey: Journey) {
            for (leg in journey.legs.filter { it.mode == TravelMode.Ride }) {
                assertFalse(leg.path.straightLine)
                assertTrue(
                    leg.path.points.zipWithNext().none { (a, b) -> roads.campuses.blocks(a, b) }
                )
                assertEquals(measured(leg.path.points).metres, leg.path.metres, 0.01)
            }
        }
        val trip = planner.plan(start, end, RentalTiming(48))
        checkOutdoor(trip)
        val ride = trip.legs.single()
        assertEquals(TravelMode.Ride, ride.mode)
        assertEquals(start, ride.from)
        assertEquals(end, ride.to)
        assertEquals(start.point, ride.path.points.first())
        assertEquals(end.point, ride.path.points.last())
        val turn = GeoPoint(120.436314, 30.434670) // 汉帛路转仰山路
        assertTrue(ride.path.points.any { it.distanceTo(turn) < 25 })
        assertTrue(ride.path.points.all { it.lat >= end.point.lat - 0.0002 })
        assertTrue("ride = ${trip.metres}", trip.metres in 1800.0..2000.0)
        assertEquals(9, trip.minutes)
        assertEquals(end.name, amapRouteIntent(ride).data!!.getQueryParameter("dname"))
        val leaving = planner.plan(inside, end)
        val arriving = planner.plan(end, inside)
        for (journey in listOf(leaving, arriving)) {
            assertTrue(journey.legs.any { it.mode == TravelMode.Ride })
            checkOutdoor(journey)
        }
        assertEquals(TravelMode.Walk, leaving.legs.first().mode)
        assertEquals(TravelMode.Walk, arriving.legs.last().mode)
        assertEquals(inside, leaving.legs.first().from)
        assertEquals(inside, arriving.legs.last().to)
    }

    @Test
    fun overviewCountsEveryActiveStationAndSkipsStreetQueries() {
        val catalog = Catalog.load(context.assets)
        val overview = StationOverview(catalog.stations)
        val extent = GeoBounds(118.0, 28.0, 122.0, 32.0)
        val activeIds = overview.active.map(Station::id).toSet()
        for (scale in listOf(0.25, 16.0, 128.0, 450.0, 960.0, 2100.0)) {
            val level = overview.level(StationOverview.band(scale))
            val labels = level.visible(extent)
            val members =
                labels.flatMap { label ->
                    val m = label.marker
                    val stations = m.stations()
                    assertEquals(m.count, stations.size)
                    assertTrue(stations.all { it.city == m.city })
                    stations.map(Station::id)
                }
            assertEquals(activeIds, members.toSet())
            assertEquals(activeIds.size, members.size)
            assertEquals(6846, labels.filter { it.marker.city == "杭州" }.sumOf { it.marker.count })
            assertEquals(1100, labels.filter { it.marker.city == "海宁" }.sumOf { it.marker.count })
            if (scale == 450.0) {
                assertTrue(labels.size in 3..99)
                val pan = GeoBounds(120.1, 30.2, 120.6, 30.5)
                assertEquals(labels.filter { pan.contains(it.position) }, level.visible(pan))
            }
            if (scale >= 960) assertEquals(2, labels.size)
            if (scale >= 128)
                for ((i, label) in labels.withIndex()) {
                    for (other in labels.drop(i + 1)) assertTrue(
                        label.position.distanceTo(other.position) + 0.01 >=
                            (label.marker.radiusDp + other.marker.radiusDp + 2) * scale
                    )
                }
        }
        assertNull(LayerKey.forStreetView(catalog.stations.first().point, 120_000.0, .65))
        assertNotNull(LayerKey.forStreetView(catalog.stations.first().point, 1000.0, .65))
    }

    @Test
    fun pinchKeepsThePointUnderTheMovingFingers() {
        val size = androidx.compose.ui.unit.IntSize(720, 392)
        val viewport = androidx.compose.ui.geometry.Size(720f, 392f)
        val focus = androidx.compose.ui.geometry.Offset(540f, 74f)
        val pan = androidx.compose.ui.geometry.Offset(13f, -9f)
        val current = Camera(GeoPoint(120.24, 30.26), 30_000.0)
        val ground = current.coordinate(focus, viewport)
        for (zoom in listOf(1f, 1.65f, .7f, 1000f)) {
            val next = current.move(focus, pan, zoom, size)
            val after = next.offset(ground, viewport)
            assertEquals((focus + pan).x.toDouble(), after.x.toDouble(), 0.02)
            assertEquals((focus + pan).y.toDouble(), after.y.toDouble(), 0.02)
        }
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
    fun amapRoutesUseCorrectModesDatumAndEncodedEndpoints() {
        val from = Place(GeoPoint(120.2950, 30.4244), "借车 A&B", "hz:1")
        val to = Place(GeoPoint(120.3880, 30.4428), "还车#2 + 西", "hz:2")
        val ride =
            JourneyLeg(from, to, TravelMode.Ride, RidePath(listOf(from.point, to.point), 1000.0))
        for (mode in listOf(TravelMode.Walk, TravelMode.Transfer, TravelMode.Ride)) {
            val intent = amapRouteIntent(ride.copy(mode = mode))
            val uri = intent.data!!
            assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
            assertEquals("com.autonavi.minimap", intent.`package`)
            assertEquals("amapuri", uri.scheme)
            assertEquals("route", uri.host)
            assertEquals("/plan/", uri.path)
            assertEquals(if (mode == TravelMode.Ride) "3" else "2", uri.getQueryParameter("t"))
            assertEquals(
                if (mode == TravelMode.Ride) "bike" else null,
                uri.getQueryParameter("rideType"),
            )
            assertEquals("1", uri.getQueryParameter("dev"))
            assertEquals(from.name, uri.getQueryParameter("sname"))
            assertEquals(to.name, uri.getQueryParameter("dname"))
            assertEquals(from.point.lon, uri.getQueryParameter("slon")!!.toDouble(), 1e-6)
            assertEquals(from.point.lat, uri.getQueryParameter("slat")!!.toDouble(), 1e-6)
            assertEquals(to.point.lon, uri.getQueryParameter("dlon")!!.toDouble(), 1e-6)
            assertEquals(to.point.lat, uri.getQueryParameter("dlat")!!.toDouble(), 1e-6)
        }
        assertThrows(IllegalArgumentException::class.java) {
            amapRouteIntent(ride.copy(mode = TravelMode.Rail))
        }
        val unavailable =
            object : android.content.ContextWrapper(context) {
                override fun startActivity(intent: android.content.Intent) {
                    throw android.content.ActivityNotFoundException()
                }
            }
        assertNotNull(openAmapRoute(unavailable, ride))
        assertNotNull(openAmapRoute(unavailable, ride.copy(mode = TravelMode.Walk)))
    }
}
