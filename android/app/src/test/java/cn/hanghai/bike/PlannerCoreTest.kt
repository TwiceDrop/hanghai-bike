package cn.hanghai.bike

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PlannerCoreTest {
    @Test
    fun queuePreservesCostsAndNodesAcrossGrowthAndTies() {
        val random = Random(37)
        val queue = SearchQueue()
        val scores = IntArray(1200) { random.nextInt(80) }
        val seen = mutableSetOf<Int>()
        scores.forEachIndexed { i, score -> queue.add(i, i + 0.25, score.toDouble()) }
        for (score in scores.sorted()) {
            assertEquals(score.toDouble(), queue.score, 0.0)
            assertTrue(seen.add(queue.node))
            assertEquals(score, scores[queue.node])
            assertEquals(queue.node + 0.25, queue.cost, 0.0)
            queue.remove()
        }
        assertEquals(0, queue.size)
    }

    @Test
    fun missingNodesAndParentsStayDistinctAcrossPages() {
        val pages = SearchPages(1031)
        for (id in listOf(0, 511, 512, 1024, 1030)) {
            assertEquals(Double.POSITIVE_INFINITY, pages.cost(id), 0.0)
            assertEquals(-1, pages.previous(id))
            pages.set(id, id * 0.5, id - 1)
        }
        assertEquals(515.0, pages.cost(1030), 0.0)
        assertEquals(511, pages.previous(512))
    }

    @Test
    fun searchCutoffPreservesHigherVotesAndDeterministicTies() {
        val lists =
            listOf((1..3000).toList().toIntArray(), intArrayOf(2900, 3000), intArrayOf(3000))
        val ids = mutableSetOf(9000)
        addFuzzyCandidates(ids, lists, 1)
        assertEquals((1..2398).toSet() + setOf(2900, 3000, 9000), ids)
        ids.clear()
        addFuzzyCandidates(ids, lists, 2)
        assertEquals(setOf(2900, 3000), ids)
        addFuzzyCandidates(ids, listOf(intArrayOf()), 1)
        assertEquals(setOf(2900, 3000), ids)
    }

    @Test
    fun importedCoordinatesAcceptBothOrdersAndRespectTheSelectedDatum() {
        val gps = parseMapPlace("30.24918，120.16863", rawGcj = false)!!
        val amap = parseMapPlace("120.16863,30.24918")!!
        assertEquals(GeoPoint(120.16863, 30.24918), gps.point)
        assertEquals(amap.point, parseMapPlace("30.24918，120.16863")!!.point)
        assertTrue(amap.point.distanceTo(gps.point) in 300.0..850.0)
        assertNull(parseMapPlace("123,456"))
    }

    @Test
    fun importsCoverTheMapEdgesAndPreviouslyAcceptedCoordinates() {
        for (point in
            listOf(
                GeoPoint(121.13, 30.40),
                GeoPoint(120.20, 28.99),
                GeoPoint(118.0, 31.0),
                GeoPoint(121.15, 28.98),
            )) {
            assertEquals(
                point,
                pointPlace(point.lon.toString(), point.lat.toString(), false, null)?.point,
            )
        }
        assertNull(pointPlace("123.0", "456.0", false, null))
        assertNull(pointPlace("121.1501", "30.40", false, null))
    }

    @Test
    fun coarseFixesKeepRefiningUntilAnAccurateFixArrives() {
        assertTrue(improvesLocation(null, 1200f))
        assertFalse(preciseLocation(1200f))
        assertFalse(preciseLocation(Float.POSITIVE_INFINITY))
        assertTrue(improvesLocation(Float.POSITIVE_INFINITY, 1200f))
        assertFalse(improvesLocation(1200f, 1199f))
        assertFalse(improvesLocation(1200f, 1500f))
        assertTrue(improvesLocation(1200f, 300f))
        assertFalse(preciseLocation(81f))
        assertTrue(improvesLocation(81f, 80f))
        assertTrue(preciseLocation(80f))
        assertFalse(improvesLocation(25f, 40f))
    }

    @Test
    fun cheapestFastestAndBestValueCanBeDifferentFares() {
        val start = Place(GeoPoint(120.3, 30.4), "起点")
        val end = Place(GeoPoint(120.4, 30.4), "终点")
        val dock = Station("test", "还车点", "杭州", end.point, null, false, "", "", false)
        fun trip(fare: Int, minutes: Int): Journey {
            val walkingMinutes = minutes - if (fare > 0) 7 else 0
            val walk =
                JourneyLeg(
                    start,
                    end,
                    TravelMode.Walk,
                    RidePath(listOf(start.point, end.point), walkingMinutes * 75.0),
                )
            return Journey(start, end, dock, listOf(walk), fare)
        }
        val options = listOf(trip(0, 60), trip(4, 46), trip(8, 40), trip(9, 42))
        assertEquals(0, sortedJourneys(options, RouteSort.Price).first().fare)
        assertEquals(8, sortedJourneys(options, RouteSort.Time).first().fare)
        assertEquals(4, sortedJourneys(options, RouteSort.Value).first().fare)
    }

    @Test
    fun tileRangesIncludeBothEdgesAndFloorNegativeCoordinates() {
        assertEquals(8..8, tileRange(0.201, 0.224))
        assertEquals(-1..1, tileRange(-0.001, 0.025))
        assertEquals(-3..-1, tileRange(-0.051, -0.025))
        assertEquals(4800..4803, tileRange(120.0, 120.075))
        assertEquals(0..0, tileRange(0.0, 0.0))
    }

    @Test
    fun displacedLinesKeepTheOrderAndBoundsOfVisibleBubbles() {
        fun label(lon: Double, lat: Double, shift: Double = 0.0): StationOverview.Label {
            val point = GeoPoint(lon, lat)
            val station = Station("test", "站点", "海宁", point, null, false, "", "", false)
            val tile = StationOverview.Tile(GeoBounds(lon, lat, lon, lat), listOf(station))
            return StationOverview.Label(StationOverview.Marker(tile), GeoPoint(lon + shift, lat))
        }
        val left = label(119.75, 30.5, 0.25)
        val middle = label(120.5, 30.0)
        val right = label(121.25, 31.0, -0.25)
        val level = StationOverview.Level(listOf(right, label(120.5, 29.5, 0.25), middle, left))
        val view = GeoBounds(120.0, 30.0, 121.0, 31.0)
        val displaced = mutableListOf<StationOverview.Label>()
        assertEquals(listOf(left, middle, right), level.visible(view, displaced))
        assertEquals(listOf(left, right), displaced)
    }

    @Test
    fun touchReusesStrokeUntilItDriftsBeyondThreePercent() {
        assertTrue(shouldUpdateStroke(Float.NaN, 100f, true))
        assertFalse(shouldUpdateStroke(100f, 97f, true))
        assertFalse(shouldUpdateStroke(100f, 103f, true))
        assertTrue(shouldUpdateStroke(100f, 96.9f, true))
        assertTrue(shouldUpdateStroke(100f, 103.1f, true))
        assertTrue(shouldUpdateStroke(100f, 101f, false))
        assertFalse(shouldUpdateStroke(101f, 101f, false))
    }

    @Test
    fun frameReaderCanCheckActiveAndFinishedGesturesWhileHistoryIsLocked() {
        val timeline = WorkTimeline()
        val reader = Executors.newSingleThreadExecutor()
        fun during(left: Long, right: Long) =
            synchronized(timeline) {
                reader
                    .submit<Boolean> { timeline.duringInteraction(left, right) }
                    .get(5, TimeUnit.SECONDS)
            }
        try {
            val map = timeline.begin(HomeWork.MapDraw, 10_000_000)
            val scroll = timeline.begin(HomeWork.Scroll, 20_000_000)
            val gesture = timeline.begin(HomeWork.Gesture, 30_000_000)
            timeline.end(map, 30_000_000)
            assertTrue(during(20_000_000, 35_000_000))
            assertFalse(during(19_999_999, 20_000_001))
            assertEquals(
                "首页滚动 10.00ms | 地图手势 5.00ms | 地图绘制 5.00ms",
                timeline.overlap(25_000_000, 35_000_000),
            )
            timeline.end(scroll, 35_000_000)
            assertTrue(during(30_000_000, 45_000_000))
            timeline.end(gesture, 40_000_000)
            assertTrue(during(20_000_000, 35_000_000))
            assertTrue(during(30_000_000, 40_000_000))
            // A frame spanning parts of two gestures is not fully inside either.
            assertFalse(during(25_000_000, 40_000_000))
            assertFalse(during(35_000_000, 40_000_001))
            assertFalse(during(30_000_000, 30_000_000))
            assertFalse(during(0, 1))
            assertEquals("", timeline.overlap(40_000_000, 50_000_000))
        } finally {
            reader.shutdownNow()
        }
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
}
