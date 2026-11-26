package cn.hanghai.bike

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MultimodalTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val catalog by lazy { Catalog.load(context.assets) }
    private val planner by lazy {
        JourneyPlanner(
            catalog,
            Planner(catalog, RoadNetwork.load(context)),
            WalkNetwork.load(context),
        )
    }

    @Test
    fun routeAndShortShareFormats() {
        val gcj = "120.16863,30.24918"
        val official = "https://uri.amap.com/navigation?from=$gcj,公园&to=120.39,30.44,车站"
        val direct = localAmapShare(official) as AmapShare.Route
        assertEquals("公园", direct.start!!.name)
        assertEquals("车站", direct.end!!.name)
        assertEquals(parseMapPlace(gcj)!!.point, direct.start!!.point)
        val short = "https://surl.amap.com/test"
        val shortRoute =
            resolveAmapShare(short) { SharePage(redirect = official.replace("https:", "http:")) }
        assertEquals(direct, shortRoute)
        val wrapped = "https://m.amap.com/?url=" + android.net.Uri.encode(official)
        assertEquals(direct, localAmapShare(wrapped))
        val hash =
            "https://m.amap.com/#/route?from%5Blnglat%5D=$gcj&from%5Bname%5D=公园&to%5Blnglat%5D=120.39,30.44&to%5Bname%5D=车站"
        assertEquals(direct, localAmapShare(hash))
        val partial =
            localAmapShare("https://uri.amap.com/navigation?from=我的位置&to=120.39,30.44,车站")
                as AmapShare.Route
        assertNull(partial.start)
        assertEquals(direct.end, partial.end)
        val json =
            """{"data":{"base":{"poiid":"B012345678","name":"甜品店","x":"120.16863","y":"30.24918"}}}"""
        val calls = mutableListOf<String>()
        fun fetch(uri: android.net.Uri): SharePage {
            calls += uri.host.orEmpty()
            return when (uri.path) {
                "/test" ->
                    SharePage(
                        body =
                            """<script>location.replace('https://www.amap.com/place/B012345678')</script>"""
                    )
                "/detail/get/detail" -> SharePage(body = json)
                else -> SharePage()
            }
        }
        val shop = resolveAmapShare(short, ::fetch) as AmapShare.Pin
        assertEquals("甜品店", shop.place.name)
        assertEquals(direct.start!!.point, shop.place.point)
        val mixed =
            resolveAmapShare(
                "https://www.amap.com/dir?from%5Bid%5D=B012345678&to=120.39,30.44,车站",
                ::fetch,
            )
                as AmapShare.Route
        assertEquals(shop.place, mixed.start)
        assertEquals(direct.end, mixed.end)
        assertNull(detailPlace(json, "B099999999", null))
        var visits = 0
        assertNull(
            resolveAmapShare(short) {
                visits++
                SharePage(redirect = "https://example.org/map")
            }
        )
        assertEquals(1, visits)
        assertNull(resolveAmapShare(short) { SharePage(redirect = short) })
    }

    @Test
    fun embeddedHttpPoiUsesTheOfficialHttpsDetailEndpoint() {
        val short = "https://surl.amap.com/test"
        val calls = mutableListOf<String>()
        val result =
            resolveAmapShare(short) { uri ->
                calls.add(uri.toString())
                when (uri.path) {
                    "/test" ->
                        SharePage(
                            body = """<a href="http://www.amap.com/place/B012345678">店铺</a>"""
                        )
                    "/detail/get/detail" ->
                        SharePage(
                            body =
                                """{"data":{"base":{"poiid":"B012345678","name":"甜品店","location":"120.16863,30.24918"}}}"""
                        )
                    else -> error("Unexpected fetch: $uri")
                }
            }
        assertEquals("甜品店", (result as AmapShare.Pin).place.name)
        assertEquals(listOf(short, "https://www.amap.com/detail/get/detail?id=B012345678"), calls)
        assertNull(
            resolveAmapShare(short) { uri ->
                assertEquals(short, uri.toString())
                SharePage(
                    body = """<a href="http://www.amap.com.example.org/place/B012345678">店铺</a>"""
                )
            }
        )
    }

    @Test
    fun deepLinkSchemeAndHostAreCaseInsensitive() {
        val expected = AmapShare.Pin(Place(GeoPoint(120.2, 30.4), "Cafe"))
        val short = "https://surl.amap.com/test"
        for (scheme in listOf("AmapUri", "AndroidAmap")) {
            val link = "$scheme://ViEwMaP?lon=120.2&lat=30.4&dev=1&name=Cafe"
            assertEquals(expected, localAmapShare(link))
            assertEquals(
                expected,
                localAmapShare("https://m.amap.com/?schema=" + android.net.Uri.encode(link)),
            )
            assertEquals(
                expected,
                resolveAmapShare(short) { SharePage(body = """<a href="$link">Cafe</a>""") },
            )
            assertEquals(expected, resolveAmapShare(short) { SharePage(redirect = link) })
        }
    }

    @Test
    fun importedShopAndCoordinateDatums() {
        val gcj = "120.16863,30.24918"
        val high = parseMapPlace(gcj)!!
        val gps = parseMapPlace("30.24918，120.16863", false)!!
        assertEquals(GeoPoint(120.16863, 30.24918), gps.point)
        assertTrue(high.point.distanceTo(gps.point) in 300.0..850.0)
        val shop = parseMapPlace("【小吃铺】 https://uri.amap.com/marker?position=$gcj")!!
        assertEquals("小吃铺", shop.name)
        assertEquals(high.point, shop.point)
        for (param in listOf("q=30.24918%2C120.16863%2C小吃铺", "p=B0123,30.24918,120.16863,小吃铺,杭州")) {
            val fromShare = parseMapPlace("https://m.amap.com/?$param")!!
            assertEquals("小吃铺", fromShare.name)
            assertEquals(high.point, fromShare.point)
        }
        assertNull(parseMapPlace("123,456"))
        assertNull(mapShareLink("https://surl.amap.com.example.org/xx"))
        assertNull(parseMapPlace("https://www.amap.com/search?center=$gcj"))
    }

    @Test
    fun changanRailConnectionComparesStationRidesWithDirectWalking() {
        val rail = RailNetwork(context.assets)
        val entry = rail.stations.single { it.name == "长安(东方学院)" }
        val dock = catalog.stations.single { it.name == "长安1202越川路汉帛路口" }
        val start = Place(dock.point, "越川路汉帛路口")
        val end = rail.stations.single { it.name == "九堡" }
        val timing = RentalTiming(48)
        val walk = WalkNetwork.load(context).path(start.point, entry.point)!!
        assertTrue(start.point.distanceTo(entry.point) < 1000 && walk.metres > 1150)
        for ((from, to) in listOf(start to entry, entry to start)) {
            val access = planner.railAccess(from, to, timing)
            assertTrue(access.any { it.mode == TravelMode.Ride && !it.path.straightLine })
            assertEquals(from.point, access.first().from.point)
            assertEquals(to.point, access.last().to.point)
            for ((left, right) in access.zipWithNext()) assertEquals(
                left.to.point,
                right.from.point,
            )
        }
        val route =
            rail
                .FarePlanner(planner.plan(start, end, timing), planner, catalog, listOf(0, 5))
                .plan(5)
        val firstLegs = route.legs.takeWhile { it.mode != TravelMode.Rail }
        assertEquals(5, route.fare)
        assertEquals(entry, firstLegs.last().to)
        assertTrue(firstLegs.any { it.mode == TravelMode.Ride && it.to.stationId != null })
        assertEquals(TravelMode.Walk, firstLegs.last().mode)
        val nearby = Place(GeoPoint(entry.point.lon + 0.00010, entry.point.lat), "站口附近")
        assertEquals(TravelMode.Walk, planner.railAccess(nearby, entry, timing).single().mode)
    }

    @Test
    fun longRentalGetsRoutableIntermediateStation() {
        fun station(p: GeoPoint) =
            catalog.stations
                .filter { it.city == "杭州" && !it.inactive }
                .minBy { it.point.distanceTo(p) }
        val from = station(GeoPoint(120.1198, 30.2817))
        val to = station(GeoPoint(120.2855, 30.3099))
        val route = planner.plan(from.asPlace(), to.asPlace())
        val rentals = route.legs.filter { it.mode == TravelMode.Ride }
        android.util.Log.i(
            "HangHaiVerify",
            rentals.joinToString { "${it.to.name} ${it.path.metres.toInt()}m" },
        )
        assertTrue(rentals.size > 1)
        assertEquals(from.id, rentals.first().from.stationId)
        assertEquals(to.id, rentals.last().to.stationId)
        assertTrue(
            rentals.dropLast(1).all {
                it.renewAfter && !catalog.byId.getValue(it.to.stationId!!).inactive
            }
        )
        assertFalse(rentals.last().renewAfter)
        for (leg in rentals) {
            assertFalse(leg.path.straightLine)
            assertFalse(leg.path.needsRenewal(route.rentalTiming))
            assertEquals(leg.to.name, amapRouteIntent(leg).data!!.getQueryParameter("dname"))
        }
        for ((a, b) in rentals.zipWithNext()) assertEquals(a.to, b.from)
    }

    @Test
    fun rentalLimitChangesBikeAndRailAccessLegsAndKeepsLaterStops() {
        val network = RailNetwork(context.assets)
        val from = network.stations.first { it.name == "临平南高铁站" }
        val to = network.stations.first { it.name == "浙大国际校区" }
        val fares = network.tripFares(from, to)
        fun plans(limit: Int): Pair<Journey, Journey> {
            val base = planner.plan(from, to, RentalTiming(limit))
            // This fare has a long bike connection at both rental limits.
            return base to network.FarePlanner(base, planner, catalog, fares).plan(5)
        }
        val (standardBike, standardRail) = plans(55)
        val (shortBike, shortRail) = plans(30)
        fun renewals(journey: Journey) = journey.legs.count { it.renewAfter }
        assertTrue(renewals(shortBike) > renewals(standardBike))
        assertTrue(renewals(shortRail) > renewals(standardRail))
        for (trip in listOf(shortBike, shortRail)) {
            assertEquals(30, trip.rentalTiming.rideLimitMinutes)
            assertTrue(
                trip.legs
                    .filter { it.mode == TravelMode.Ride }
                    .none { it.path.needsRenewal(trip.rentalTiming) }
            )
        }
        val tight = planner.plan(from, to, RentalTiming(15))
        val bikeLegs = tight.legs.filter { it.mode == TravelMode.Ride }
        val over = bikeLegs.indexOfFirst { it.path.needsRenewal(tight.rentalTiming) }
        assertTrue(over >= 0 && bikeLegs.drop(over + 1).any { it.renewAfter })
    }

    @Test
    fun faresRunFromZeroToFullFareAndSelectExactRoutes() {
        val network = RailNetwork(context.assets)
        fun index(name: String) =
            network.stations.indexOfFirst { it.name == name }.also { assertTrue(it >= 0) }
        fun fare(a: String, b: String) = network.fare(index(a), index(b))
        val boundary = "临平南高铁站"
        val end = "浙大国际校区"
        assertEquals(2, fare(boundary, "许村"))
        assertEquals(4, fare(boundary, "海宁高铁西站"))
        assertEquals(9, fare(boundary, end))
        assertEquals(fare("武林广场", boundary) + 9, fare("武林广场", end))
        val from = network.stations[index(boundary)]
        val to = network.stations[index(end)]
        val base = planner.plan(from, to)
        val fares = listOf(0, 2, 3, 4, 5, 6, 7, 8, 9)
        assertEquals(fares, network.tripFares(from, to))
        assertEquals(fares, network.tripFares(to, from))
        assertEquals(listOf(0), network.tripFares(from, from))
        assertEquals(listOf(0, 2), network.tripFares(from, network.stations[index("许村")]))
        assertEquals(
            fare("武林广场", end),
            network.tripFares(network.stations[index("武林广场")], to).last(),
        )
        val farePlanner = network.FarePlanner(base, planner, catalog, fares)
        assertSame(base, farePlanner.plan(0))
        val options = fares.drop(1).map { farePlanner.plan(it) }
        assertEquals(fares.drop(1), options.map { it.fare })
        val all = options + base
        val byTime = sortedJourneys(all, RouteSort.Time)
        val byPrice = sortedJourneys(all, RouteSort.Price)
        val byValue = sortedJourneys(all, RouteSort.Value)
        assertEquals(all.sortedWith(compareBy(Journey::minutes, Journey::fare)), byTime)
        assertEquals(fares, byPrice.map { it.fare })
        assertEquals(9, byTime.first().fare)
        assertEquals(5, byValue.first().fare)
        assertEquals(fares, byValue.map { it.fare }.sorted())
        val equalTime = base.copy(fare = 2)
        for (order in RouteSort.entries) {
            assertTrue(sortedJourneys(emptyList(), order).isEmpty())
            assertEquals(listOf(base), sortedJourneys(listOf(base), order))
            assertEquals(listOf(base, equalTime), sortedJourneys(listOf(equalTime, base), order))
        }
        assertTrue(options.any { it.fare < 9 })
        assertTrue(options.any { it.fare == 9 && it.legs.sumOf { l -> l.train?.stops ?: 0 } == 11 })
        for (j in options) {
            assertTrue(j.fare in 2..9)
            assertEquals(from.point, j.legs.first().from.point)
            assertEquals(to.point, j.legs.last().to.point)
            for ((a, b) in j.legs.zipWithNext()) assertEquals(a.to.point, b.from.point)
            android.util.Log.i(
                "HangHaiVerify",
                "票价${j.fare}, ${j.minutes}分钟, 站数${j.legs.sumOf { it.train?.stops ?: 0 }}, ${j.legs.map { it.title() }}",
            )
        }
    }

    @Test
    fun embeddedAndRedirectedDeepLinkRoutesForwardPoiFetcher() {
        val short = "https://surl.amap.com/routehop"
        val json =
            """{"data":{"base":{"poiid":"B012345678","name":"甜品店","x":"120.16863","y":"30.24918"}}}"""
        fun fetch(uri: android.net.Uri): SharePage =
            when (uri.path) {
                "/routehop" ->
                    SharePage(
                        body =
                            """<a href="androidamap://route?from%5Bid%5D=B012345678&to=120.39,30.44,车站">打开高德</a>"""
                    )
                "/redirecthop" ->
                    SharePage(redirect = "amapuri://route?did=B012345678&from=120.39,30.44,起点")
                "/detail/get/detail" -> SharePage(body = json)
                else -> SharePage()
            }

        val embeddedRoute = resolveAmapShare(short, ::fetch) as AmapShare.Route
        assertEquals("甜品店", embeddedRoute.start!!.name)
        assertEquals("车站", embeddedRoute.end!!.name)

        val redirectedRoute =
            resolveAmapShare("https://surl.amap.com/redirecthop", ::fetch) as AmapShare.Route
        assertEquals("起点", redirectedRoute.start!!.name)
        assertEquals("甜品店", redirectedRoute.end!!.name)
    }

    @Test
    fun importedShopsPreserveOptionalStationIds() {
        val isolated =
            object : android.content.ContextWrapper(context) {
                override fun getSharedPreferences(name: String, mode: Int) =
                    baseContext.getSharedPreferences("test_shops_$name", mode)
            }
        val prefs = isolated.getSharedPreferences("imported_places", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        try {
            val shops = ImportedShops(isolated)
            val dock = Place(GeoPoint(120.30, 30.42), "站点A", "hz:100")
            val pin = Place(GeoPoint(120.31, 30.43), "门店B")
            shops.remember(pin)
            shops.remember(dock)
            assertEquals(listOf(dock, pin), shops.all())
            assertEquals(listOf(pin), shops.remove(dock))
        } finally {
            prefs.edit().clear().apply()
        }
    }
}
