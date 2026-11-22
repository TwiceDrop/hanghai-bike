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
    fun planDoorToDoorAndGuideAlongTheRoute() {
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
        for (leg in route.legs) {
            val line = Guidance(leg.path.points)
            assertEquals(0.0, line.locate(leg.path.points.first()).gap, 0.01)
            assertEquals(0.0, line.locate(leg.path.points.last()).remaining, 1.0)
        }
    }

    @Test
    fun rightTurnAndOffRoute() {
        val line =
            Guidance(
                listOf(GeoPoint(120.0, 30.0), GeoPoint(120.0, 30.001), GeoPoint(120.001, 30.001))
            )
        assertEquals("右转", line.turns.single().direction)
        assertTrue(line.locate(GeoPoint(120.002, 30.0)).gap > 50)
    }
}
