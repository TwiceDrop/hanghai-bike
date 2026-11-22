package cn.hanghai.bike

import android.app.Activity
import android.app.Instrumentation.ActivityMonitor
import android.app.Instrumentation.ActivityResult
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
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
    fun planningButtonOpensFirstRideDirectly() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val outgoing = LinkedBlockingQueue<Intent>()
        val monitor =
            object : ActivityMonitor() {
                override fun onStartActivity(intent: Intent): ActivityResult? {
                    if (intent.`package` != "com.autonavi.minimap") return null
                    outgoing.add(Intent(intent))
                    return ActivityResult(Activity.RESULT_OK, null)
                }
            }
        instrumentation.addMonitor(monitor)
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val deadline = SystemClock.elapsedRealtime() + 120_000
                var clicked = false
                while (!clicked && SystemClock.elapsedRealtime() < deadline) {
                    val root = instrumentation.uiAutomation.rootInActiveWindow
                    var node = root?.findAccessibilityNodeInfosByText("规划并打开高德")?.firstOrNull()
                    while (node != null && !node.isClickable) node = node.parent
                    clicked = node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                    if (!clicked) SystemClock.sleep(250)
                }
                assertTrue("Could not activate the planning button", clicked)
                val uri = outgoing.poll(180, TimeUnit.SECONDS)?.data
                assertNotNull("No direct AMap handoff after planning", uri)
                assertEquals("保健路南", uri!!.getQueryParameter("sname"))
                assertEquals("南大街南", uri.getQueryParameter("dname"))
                assertEquals("3", uri.getQueryParameter("t"))
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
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
