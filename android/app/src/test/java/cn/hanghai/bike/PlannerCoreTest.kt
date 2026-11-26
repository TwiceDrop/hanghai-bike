package cn.hanghai.bike

import java.nio.ByteBuffer
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PlannerCoreTest {
    @Test
    fun returnReminderUsesTheRentalLimitAndNeverFiresAtStart() {
        val start = 12_000L
        val timer = RideTimerSnapshot(start, 50_000L, 55, targetStation = "南大街南")
        for ((limit, after) in listOf(55 to 50, 15 to 10, 6 to 1, 5 to 1, 1 to 1)) {
            val rental = timer.copy(limitMinutes = limit)
            val due = start + after * 60_000L
            assertEquals(after * 60_000L, rental.remindAfterMs)
            assertFalse(rental.reminderDue(due - 1))
            assertTrue(rental.reminderDue(due))
            assertEquals((limit - after) * 60_000L, rental.remainingLimitMs(due))
        }
        assertEquals(53 * 60_000L, timer.copy(warnBeforeMinutes = 2).remindAfterMs)
    }

    @Test
    fun staleEarlyAndAlreadyDeliveredAlarmsCannotNotifyTheCurrentRental() {
        val timer = RideTimerSnapshot(120_000L, 900_000L, 15)
        val due = timer.startedElapsedMs + timer.remindAfterMs
        assertFalse(timer.acceptsAlarm(10_000L, due))
        assertFalse(timer.acceptsAlarm(timer.startedElapsedMs, due - 1))
        assertTrue(timer.acceptsAlarm(timer.startedElapsedMs, due))
        assertFalse(timer.copy(notified = true).acceptsAlarm(timer.startedElapsedMs, due + 1))
    }

    @Test
    fun expiryRequiresTheCurrentRentalAndDoesNotDependOnWarningDelivery() {
        val timer = RideTimerSnapshot(12_000L, 50_000L, 55)
        val end = timer.startedElapsedMs + 55 * 60_000L
        for (notified in listOf(false, true)) {
            val current = timer.copy(notified = notified)
            assertFalse(current.acceptsExpiry(current.startedElapsedMs, end - 1))
            assertTrue(current.acceptsExpiry(current.startedElapsedMs, end))
            assertTrue(current.acceptsExpiry(current.startedElapsedMs, end + 10_000))
            assertFalse(current.acceptsExpiry(current.startedElapsedMs - 1, end))
        }
    }

    @Test
    fun rentalCountdownFormatsRemainingAndOverdueDurations() {
        val timer = RideTimerSnapshot(12_000L, 50_000L, 55)
        val limit = timer.startedElapsedMs + 55 * 60_000L
        assertEquals("49:18", formatTimerDuration(timer.remainingLimitMs(limit - 2_958_000L)))
        assertEquals("00:01", formatTimerDuration(timer.remainingLimitMs(limit - 1)))
        assertEquals("00:00", formatTimerDuration(timer.remainingLimitMs(limit)))
        assertEquals("已超时 01:25", formatTimerDuration(timer.remainingLimitMs(limit + 85_000L)))
    }

    @Test
    fun rentalClockAcceptsSleepButExpiresOnRebootOrWallClockJumps() {
        val timer = RideTimerSnapshot(100_000L, 1_000_000L, 55)
        assertTrue(timer.isValidForClock(100_000L, 1_000_000L))
        assertTrue(timer.isValidForClock(3_700_000L, 4_600_000L))
        assertTrue(timer.isValidForClock(101_000L, 1_002_000L))
        assertFalse(timer.isValidForClock(99_999L, 1_000_000L))
        assertFalse(timer.isValidForClock(101_000L, 1_601_000L))
        assertFalse(timer.isValidForClock(101_000L, 401_000L))
    }

    @Test
    fun relayAdvancesPastCompletedLegsAndWrapsToOutstandingOnes() {
        val start = RelayProgress()
        assertNull(start.activeLeg)
        assertNull(relayFocus(0, null, emptySet()))
        assertEquals(0, relayFocus(4, null, emptySet()))
        assertEquals(0, relayFocus(4, 99, emptySet()))
        assertEquals(2, relayFocus(4, 2, emptySet()))
        val outOfOrder = start.complete(1, 4)
        assertEquals(2, outOfOrder.activeLeg)
        val first = outOfOrder.complete(0, 4)
        assertEquals(2, first.activeLeg)
        val last = first.complete(3, 4)
        assertEquals(2, last.activeLeg)
        val done = last.complete(2, 4)
        assertEquals(setOf(0, 1, 2, 3), done.completedLegs)
        assertNull(done.activeLeg)
        assertNull(relayFocus(4, 1, done.completedLegs))
        assertEquals(done, done.complete(4, 4))
    }

    @Test
    fun reborrowingPicksTheFollowingRideDestinationAcrossOtherModes() {
        val station = Place(GeoPoint(120.3, 30.4), "甲站")
        val ride =
            JourneyLeg(station, station, TravelMode.Ride, RidePath(listOf(station.point), 0.0))
        val legs =
            listOf(
                ride,
                ride.copy(mode = TravelMode.Transfer),
                ride.copy(to = station.copy(name = "乙站")),
            )
        assertEquals(listOf(2), RelayProgress(0).followingRentalLegs(legs, currentLeg = 0))
        assertEquals(listOf(2), RelayProgress(2).followingRentalLegs(legs, currentLeg = 0))
        assertTrue(RelayProgress().followingRentalLegs(emptyList(), currentLeg = 0).isEmpty())
        assertEquals(listOf(2, 3), RelayProgress().followingRentalLegs(legs + ride, currentLeg = 0))
        assertTrue(RelayProgress(completedLegs = setOf(2)).followingRentalLegs(legs, currentLeg = 0).isEmpty())
    }

    @Test
    fun stationDetailsDistinguishVerifiedSamplesAndEstimatedWalks() {
        val station =
            Station("test", "站点", "杭州", GeoPoint(120.3, 30.4), "007", false, "", "", false)
        assertEquals("底表收录（未现场核对）", station.verificationLabel())
        assertEquals(
            "叮达样本已核对 · 2026-01-02",
            station.copy(checked = true, date = "2026-01-02").verificationLabel(),
        )
        val walk = RidePath(listOf(station.point), 185.0)
        assertEquals("步行 185 米 · 约 3 分钟", walk.walkLabel())
        assertEquals("直线 185 米 · 步行粗估 4 分钟", walk.copy(straightLine = true).walkLabel())
    }

    @Test
    fun clearingTripAvoidanceRetainsPermanentStationsAndProtectsBothTransferStops() {
        val permanent = setOf("both", "closed", "transferA")
        val session = setOf("both", "full", "transferB")
        val transfers = setOf("transferA", "transferB")
        assertEquals(
            setOf("both", "closed", "full"),
            effectiveAvoided(permanent, session, transfers),
        )
        assertEquals(setOf("both", "closed"), effectiveAvoided(permanent, emptySet(), transfers))
    }

    @Test
    fun rentalDistancesAndRenewalThresholdFollowPace() {
        val defaults = RentalTiming()
        assertEquals(55, defaults.rideLimitMinutes)
        assertEquals(12_925.0, defaults.limitMetres, 0.0)
        assertEquals(11_280.0, defaults.targetMetres, 0.0)
        assertEquals(RentalTiming(55, RidePace.Standard, RideStyle.Standard), defaults)

        for ((pace, speed) in
            listOf(RidePace.Relaxed to 185.0, RidePace.Standard to 235.0, RidePace.Fast to 285.0)) {
            val timing = RentalTiming(30, pace)
            val limit = 30 * speed
            assertEquals(limit, timing.limitMetres, 0.0)
            assertEquals(limit * 48 / 55, timing.targetMetres, 0.0)
            assertFalse(RidePath(emptyList(), limit).needsRenewal(timing))
            assertTrue(RidePath(emptyList(), limit + 1).needsRenewal(timing))
        }
    }

    @Test
    fun routeStylesPreserveAdmissibleWeightsAndDistinguishPreferences() {
        assertArrayEquals(
            doubleArrayOf(1.0, 1.0, 1.10, 1.35, 1.48),
            RideStyle.Standard.weights,
            0.0,
        )
        assertArrayEquals(
            doubleArrayOf(1.0, 1.0, 1.28, 2.15, 1.85),
            RideStyle.Greenway.weights,
            0.0,
        )
        for (style in RideStyle.entries) {
            assertTrue(style.weights.all { it >= 1.0 })
        }
        val timing = RentalTiming(48)
        assertEquals(timing, timing.copy())
        assertNotEquals(timing, timing.copy(pace = RidePace.Fast))
        assertNotEquals(timing, timing.copy(style = RideStyle.Greenway))
    }

    @Test
    fun journeyUsesPersonalPaceForRidingOnly() {
        val start = Place(GeoPoint(120.3, 30.4), "起点")
        val dock = Station("test", "还车点", "杭州", GeoPoint(120.32, 30.4), null, false, "", "", false)
        val end = dock.asPlace()
        val ride =
            JourneyLeg(
                start,
                end,
                TravelMode.Ride,
                RidePath(listOf(start.point, end.point), 2115.0),
            )
        val trip = Journey(start, end, dock, listOf(ride), rentalTiming = RentalTiming(48))
        assertEquals(9, trip.minutes)

        val walk = JourneyLeg(end, end, TravelMode.Walk, RidePath(listOf(end.point), 150.0))
        for ((pace, expectedMinutes) in
            listOf(RidePace.Relaxed to 14, RidePace.Standard to 11, RidePace.Fast to 10)) {
            val timing = trip.rentalTiming.copy(pace = pace)
            val mixed = trip.copy(legs = listOf(ride, walk), rentalTiming = timing)
            assertEquals(expectedMinutes, mixed.minutes)
            assertEquals(2115.0 / pace.metresPerMinute + 2, mixed.travelMinutes, 0.0)
        }
    }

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
    fun searchResetDropsOldCostsParentsAndFrontier() {
        val search = SearchWorkspace(1031)
        val pages = search.pages
        val queue = search.queue
        for (node in 0..600) {
            pages.set(node, node.toDouble(), node - 1)
            queue.add(node, 0.0, node.toDouble())
        }
        repeat(4) { round ->
            search.reset()
            assertEquals(0, queue.size)
            for (node in listOf(0, 511, 512, 600, 1030)) {
                assertEquals(Double.POSITIVE_INFINITY, pages.cost(node), 0.0)
                assertEquals(-1, pages.previous(node))
            }
            pages.set(512, 7.0, 511)
            pages.set(512, round.toDouble(), 1030)
            assertEquals(round.toDouble(), pages.cost(512), 0.0)
            assertEquals(1030, pages.previous(512))
            queue.add(512, 7.0, 10.0)
            queue.add(1030, 3.0, 5.0)
            assertEquals(1030, queue.node)
            queue.remove()
            assertEquals(512, queue.node)
            assertEquals(7.0, queue.cost, 0.0)
        }
    }

    @Test
    fun generationRolloverClearsFirstGenerationStampsOnEveryPage() {
        val pages = SearchPages(1025)
        for (node in listOf(0, 512, 1024)) pages.set(node, 1.0, 17)
        // Exercise the rollover without running two billion searches.
        pages.javaClass.getDeclaredField("generation").apply {
            isAccessible = true
            setInt(pages, Int.MAX_VALUE)
        }
        pages.set(511, 2.0, 3)
        pages.reset()
        for (node in listOf(0, 511, 512, 1024)) {
            assertEquals(Double.POSITIVE_INFINITY, pages.cost(node), 0.0)
            assertEquals(-1, pages.previous(node))
        }
        pages.set(0, 4.0, 512)
        assertEquals(4.0, pages.cost(0), 0.0)
        assertEquals(512, pages.previous(0))
    }

    @Test
    fun simultaneousSearchesCanReuseTheSameNodeIdsIndependently() {
        val pool = Executors.newFixedThreadPool(4)
        val barrier = CyclicBarrier(4)
        try {
            val searches =
                (0 until 4).map { worker ->
                    pool.submit {
                        val search = SearchWorkspace(1025)
                        repeat(12) { round ->
                            search.reset()
                            assertEquals(-1, search.pages.previous(512))
                            search.pages.set(512, round.toDouble(), worker)
                            search.queue.add(worker, round.toDouble(), 1.0)
                            barrier.await(5, TimeUnit.SECONDS)
                            assertEquals(worker, search.pages.previous(512))
                            assertEquals(worker, search.queue.node)
                        }
                    }
                }
            searches.forEach { it.get(10, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun railChoicesPreferVerifiedRoutesThenExactTimeThenLessWalking() {
        val start = Place(GeoPoint(120.3, 30.4), "起点")
        val end = Place(GeoPoint(120.4, 30.4), "终点")
        val dock = Station("test", "还车点", "杭州", end.point, null, false, "", "", false)
        fun route(walk: Double, ride: Double, estimated: Boolean = false): Journey {
            val legs =
                listOf(
                    JourneyLeg(
                        start,
                        end,
                        TravelMode.Walk,
                        RidePath(listOf(start.point, end.point), walk),
                    ),
                    JourneyLeg(
                        end,
                        end,
                        TravelMode.Ride,
                        RidePath(listOf(end.point), ride, estimated),
                    ),
                )
            return Journey(start, end, dock, legs, fare = 2)
        }
        val shorterWalk = route(37.5, 235.0)
        val longerWalk = route(112.5, 0.0)
        val slower = route(0.0, 235.0 * 1.75)
        val nextMinute = route(0.0, 235.0 * 2.25)
        val estimated = route(0.0, 1.0, true)
        assertEquals(shorterWalk.travelMinutes, longerWalk.travelMinutes, 0.0)
        assertEquals(slower.minutes, shorterWalk.minutes)
        val order = listOf(shorterWalk, longerWalk, slower, nextMinute, estimated)
        assertEquals(order, order.reversed().sortedWith(railJourneyOrder))
    }

    @Test
    fun sameStationSharesOneSearchWhileOtherStationsRunConcurrently() {
        val calls = AtomicIntegerArray(2)
        val bothComputing = CountDownLatch(2)
        val release = CountDownLatch(1)
        val cache = StationAccessCache { station ->
            calls.incrementAndGet(station)
            bothComputing.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            ArrayList<JourneyLeg>()
        }
        val pool = Executors.newFixedThreadPool(4)
        try {
            val futures =
                listOf(0, 0, 1, 1).map { station ->
                    pool.submit<List<JourneyLeg>> { cache[station] }
                }
            assertTrue(bothComputing.await(5, TimeUnit.SECONDS))
            release.countDown()
            val results = futures.map { it.get(5, TimeUnit.SECONDS) }
            assertSame(results[0], results[1])
            assertSame(results[2], results[3])
            assertNotSame(results[0], results[2])
            assertEquals(1, calls[0])
            assertEquals(1, calls[1])
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun unreachableStationsAreRememberedAndInterruptedSearchesCanRetry() {
        val calls = AtomicInteger()
        val cache = StationAccessCache { station ->
            val attempt = calls.incrementAndGet()
            if (station == 0) throw NoOutdoorRoute()
            if (attempt == 2) throw InterruptedException()
            emptyList()
        }
        repeat(2) { assertThrows(NoOutdoorRoute::class.java) { cache[0] } }
        assertEquals(1, calls.get())
        assertThrows(InterruptedException::class.java) { cache[1] }
        assertTrue(cache[1].isEmpty())
        assertEquals(3, calls.get())
    }

    @Test
    fun searchKeysReuseNormalizedNamesAndMatchUnicodeNormalization() {
        fun reference(text: String) =
            Normalizer.normalize(text, Normalizer.Form.NFKC)
                .lowercase(Locale.ROOT)
                .filter(Char::isLetterOrDigit)

        for (text in listOf("杭州灵隐寺", "lingyinsi", "7437", "海宁a10")) {
            assertSame(text, searchKey(text))
            assertEquals(reference(text), searchKey(text))
        }
        for (text in
            listOf("", "LiNg Yin SI", "ＡＢＣ１２３", "\uF900桥", "①号线·Ａ-７", "İÉe\u0301", "ΟΣ", "🌉东站")) {
            assertEquals(text, reference(text), searchKey(text))
        }
        // The platform's Unicode version determines which characters here are assigned.
        for (ch in '\u4e00'..'\u9fff') {
            val text = ch.toString()
            assertEquals(text, reference(text), searchKey(text))
        }
    }

    @Test
    fun nameFragmentsAllowOneEditAtTheLastPossibleOffset() {
        val query = "灵隐寺院"
        for (ending in listOf("灵隐寺院", "灵寺院", "灵隐寺", "灵隐古寺院", "灵隐伺院", "灵寺隐院")) {
            assertTrue(ending, nearName(query, "西湖区" + ending))
        }
        assertTrue(nearName(query, "隐寺院"))
        assertFalse(nearName(query, "寺院"))
        assertFalse(nearName(query, "西湖区寺院"))
        assertFalse(nearName(query, "灵音伺院"))
        assertFalse(nearName("灵隐", "灵"))
        assertFalse(nearName("灵", "灵隐寺"))
        assertFalse(nearName("", "灵隐寺"))
    }

    @Test
    fun cityPrefixesRespectTheFilterAndPreferTheLongerPrefix() {
        assertEquals("杭州" to "灵隐伺", citySearchTerm("杭州灵隐伺", null))
        assertEquals("杭州" to "灵隐伺", citySearchTerm("杭州市灵隐伺", "杭州"))
        assertEquals("海宁" to "盐官", citySearchTerm("海宁盐官", "海宁"))
        assertEquals("海宁" to "盐官", citySearchTerm("海宁市盐官", null))
        assertNull(citySearchTerm("杭州灵隐伺", "海宁"))
        assertNull(citySearchTerm("海宁", null))
        assertNull(citySearchTerm("灵隐寺", "杭州"))
    }

    @Test
    fun onlyLongNumericQueriesCanRestrictResultsToStations() {
        for (query in listOf("", "1", "10", "10号线", "a437")) {
            assertFalse(query, isStationNumberQuery(query))
        }
        for (query in listOf("001", "7437", searchKey("７４３７"))) {
            assertTrue(query, isStationNumberQuery(query))
        }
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

    @Test
    fun transitProgressWeightsPreserveFloorAndScaleByDuration() {
        val a = Place(GeoPoint(120.20, 30.25), "起点")
        val b = Place(GeoPoint(120.21, 30.26), "借车站", "hz:1")
        val c = Place(GeoPoint(120.30, 30.30), "地铁口", "hz:2")
        val d = Place(GeoPoint(120.50, 30.40), "长安", "rail:ca")
        val e = Place(GeoPoint(120.51, 30.40), "终点")
        val legs =
            listOf(
                JourneyLeg(a, b, TravelMode.Walk, RidePath(listOf(a.point, b.point), 75.0)),
                JourneyLeg(b, c, TravelMode.Ride, RidePath(listOf(b.point, c.point), 7050.0), "杭州"),
                JourneyLeg(
                    c,
                    d,
                    TravelMode.Rail,
                    RidePath(listOf(c.point, d.point), 18_000.0),
                    train = TrainSection("杭海城际", stops = 6, seconds = 1200, direction = "浙大国际校区"),
                ),
                JourneyLeg(d, e, TravelMode.Walk, RidePath(listOf(d.point, e.point), 75.0)),
            )

        assertTrue(legProgressWeights(emptyList(), RidePace.Standard).isEmpty())
        assertEquals(listOf(1f), legProgressWeights(legs.take(1), RidePace.Standard))

        val weights = legProgressWeights(legs, RidePace.Standard)
        assertEquals(4, weights.size)
        assertEquals(1.0f, weights.sum(), 1e-4f)
        assertTrue(weights.all { it >= 0.08f })
        assertTrue(weights[1] > weights[2])
        assertTrue(weights[2] > weights[0])
        assertEquals(weights[0], weights[3], 1e-4f)
    }

    @Test
    fun timelineStagesKeepDepartureUpcomingUntilFirstLegCompletes() {
        assertEquals(LegStage.Current, legStage(0, focusIndex = 0, completedLegs = setOf(0)))
        assertEquals(
            listOf(LegStage.Current, LegStage.Upcoming, LegStage.Upcoming, LegStage.Upcoming),
            (0..3).map { stopStage(it, focusIndex = 0, completedLegs = emptySet(), legCount = 3) },
        )
        assertEquals(
            listOf(LegStage.Upcoming, LegStage.Upcoming, LegStage.Current, LegStage.Upcoming),
            (0..3).map { stopStage(it, focusIndex = 2, completedLegs = emptySet(), legCount = 3) },
        )
        assertEquals(
            listOf(LegStage.Completed, LegStage.Current, LegStage.Upcoming, LegStage.Upcoming),
            (0..3).map { stopStage(it, focusIndex = 1, completedLegs = setOf(0), legCount = 3) },
        )
        assertEquals(
            listOf(LegStage.Completed, LegStage.Current, LegStage.Upcoming),
            (0..2).map { legStage(it, focusIndex = 1, completedLegs = setOf(0)) },
        )
        assertEquals(
            listOf(LegStage.Completed, LegStage.Completed, LegStage.Completed, LegStage.Completed),
            (0..3).map { stopStage(it, focusIndex = null, completedLegs = setOf(0, 1, 2), legCount = 3) },
        )
    }

    @Test
    fun legModeTagAndShortSpanSummarizeModesAndEstimates() {
        val from = Place(GeoPoint(120.20, 30.25), "A")
        val to = Place(GeoPoint(120.22, 30.26), "B")
        val walk = JourneyLeg(from, to, TravelMode.Walk, RidePath(emptyList(), 75.0))
        val transfer = JourneyLeg(from, to, TravelMode.Transfer, RidePath(emptyList(), 150.0))
        val ride =
            JourneyLeg(from, to, TravelMode.Ride, RidePath(emptyList(), 2350.0), city = "杭州")
        val straightRide =
            JourneyLeg(from, to, TravelMode.Ride, RidePath(emptyList(), 2350.0, straightLine = true))
        val rail =
            JourneyLeg(
                from,
                to,
                TravelMode.Rail,
                RidePath(emptyList(), 8000.0),
                train = TrainSection("1号线", stops = 5, seconds = 600, direction = "萧山国际机场"),
            )

        assertEquals("步行", legModeTag(walk))
        assertEquals("1分", legShortSpan(walk, RidePace.Standard))
        assertEquals("换借", legModeTag(transfer))
        assertEquals("2分", legShortSpan(transfer, RidePace.Standard))
        assertEquals("杭州骑行", legModeTag(ride))
        assertEquals("10分", legShortSpan(ride, RidePace.Standard))
        assertEquals("骑行", legModeTag(straightRide))
        // The planner applies a 1.35 detour allowance to an unverified 2,350 m ride.
        assertEquals(13.5, straightRide.estimatedMinutes(RidePace.Standard), 1e-9)
        assertEquals("粗估14分", legShortSpan(straightRide, RidePace.Standard))
        assertEquals("1号线", legModeTag(rail))
        assertEquals("5站", legShortSpan(rail, RidePace.Standard))
    }

    @Test
    fun routeMapAutoHidesStationsForFocusedTripUnlessOverriddenOrPicking() {
        assertTrue(shouldShowAllStations(hasBothEndpoints = false, picking = null, showStationsOverride = null))
        assertFalse(shouldShowAllStations(hasBothEndpoints = true, picking = null, showStationsOverride = null))
        assertTrue(shouldShowAllStations(hasBothEndpoints = true, picking = "起点", showStationsOverride = null))
        assertTrue(shouldShowAllStations(hasBothEndpoints = true, picking = null, showStationsOverride = true))
        assertFalse(shouldShowAllStations(hasBothEndpoints = true, picking = null, showStationsOverride = false))
    }

    @Test
    fun dimmedRouteLegsStayOpaqueAndDesaturatedWhileBoundsCoverAllPoints() {
        val focused = routeLegStrokeColor(HangzhouGreen, focused = true, dark = false)
        val dimmedLight = routeLegStrokeColor(HangzhouGreen, focused = false, dark = false)
        val dimmedDark = routeLegStrokeColor(HangzhouGreen, focused = false, dark = true)
        assertEquals(HangzhouGreen, focused)
        assertNotEquals(HangzhouGreen, dimmedLight)
        assertNotEquals(HangzhouGreen, dimmedDark)
        assertEquals(1f, dimmedLight.alpha, 1e-4f)
        assertEquals(1f, dimmedDark.alpha, 1e-4f)

        val a = Place(GeoPoint(120.20, 30.25), "A")
        val mid = GeoPoint(120.23, 30.29)
        val b = Place(GeoPoint(120.25, 30.27), "B")
        val leg = JourneyLeg(a, b, TravelMode.Ride, RidePath(listOf(a.point, mid, b.point), 4000.0))
        val bounds = legGeoBounds(leg)
        assertEquals(120.20, bounds.west, 1e-6)
        assertEquals(120.25, bounds.east, 1e-6)
        assertEquals(30.25, bounds.south, 1e-6)
        assertEquals(30.29, bounds.north, 1e-6)
    }

    @Test
    fun hyperIslandPayloadBuildsValidCountdownAndEscapesText() {
        assertEquals("已超时", shortIslandChipText(-1_000L))
        assertEquals("已超时", shortIslandChipText(0L))
        assertNull(shortIslandChipText(1L))
        assertNull(shortIslandChipText(180_000L))

        val countdown =
            buildHyperIslandParamJson(
                title = "免费还车 \"测试\"",
                subtitle = "目标：杭州\\西湖\n2号桩",
                statusLabel = "免费骑行中",
                timerWhenWallMs = 2_000_000L,
                nowWallMs = 1_000_000L,
                enableFloat = true,
            )
        assertTrue(countdown.contains(""""param_v2""""))
        assertTrue(countdown.contains(""""param_island""""))
        assertTrue(countdown.contains(""""smallIslandArea":{"picInfo":{"type":1,"pic":"miui.focus.pic_bike"}}"""))
        val bigIsland = countdown.substringAfter(""""bigIslandArea":""", "")
        assertTrue(bigIsland.contains(""""sameWidthDigitInfo":{"timerInfo":{"timerType":-1"""))
        assertTrue(bigIsland.contains(""""timerWhen":2000000,"timerTotal":0,"timerSystemCurrent":1000000"""))
        assertTrue(countdown.contains(""""aodTitle":"待还车""""))
        assertTrue(countdown.contains("""\"测试\""""))
        assertTrue(countdown.contains("""杭州\\西湖\n2号桩"""))

        val overtime =
            buildHyperIslandParamJson(
                title = "免费还车 · 已超时",
                subtitle = "请就近还车",
                statusLabel = "已超免费时长",
                timerWhenWallMs = 900_000L,
                nowWallMs = 1_000_000L,
                enableFloat = true,
            )
        assertTrue(overtime.contains(""""timerType":1"""))
        assertTrue(overtime.contains(""""aodTitle":"已超时""""))
    }

    @Test
    fun hyperIslandBoundsImportedNamesWithoutSplittingUnicode() {
        val subtitle = "站".repeat(119) + "🚲" + "西湖".repeat(2_000)
        val payload = buildHyperIslandParamJson(
            title = "免费还车",
            subtitle = subtitle,
            statusLabel = "骑行中",
            timerWhenWallMs = 2_000_000L,
            nowWallMs = 1_000_000L,
            enableFloat = false,
        )
        assertTrue(payload.contains("\"" + "站".repeat(119) + "\""))
        assertTrue(payload.none { it.isSurrogate() })
        assertTrue(payload.toByteArray().size < 3_072)
    }

    @Test
    fun streetTileGridCoversViewSeamlesslyAndRespectsZoomCutoff() {
        val samplePoint = GeoPoint(120.20, 30.25)
        val view =
            GeoBounds(
                samplePoint.lon - 0.008,
                samplePoint.lat - 0.005,
                samplePoint.lon + 0.008,
                samplePoint.lat + 0.005,
            )
        assertTrue(visibleTileKeys(view, 25_000.0, detail = 2, dark = false).isEmpty())

        val keys = visibleTileKeys(view, 1200.0, detail = 3, dark = false)
        assertTrue(keys.isNotEmpty())
        assertTrue(keys.size <= 24)
        val first = keys.first()
        val eastNeighbor = first.copy(tx = first.tx + 1)
        val northNeighbor = first.copy(ty = first.ty + 1)
        assertEquals(first.bounds().east, eastNeighbor.bounds().west, 1e-12)
        assertEquals(first.bounds().north, northNeighbor.bounds().south, 1e-12)
        val padded = first.queryBounds()
        assertTrue(padded.west < first.bounds().west)
        assertTrue(padded.east > first.bounds().east)
        assertTrue(padded.south < first.bounds().south)
        assertTrue(padded.north > first.bounds().north)
    }

    @Test
    fun streetTilesCoverTheWholePickerAtTheSameZoomAsTheHomeMap() {
        val width = 2_000.0
        for (height in listOf(190, 350, 800)) {
            for (lon in listOf(120.20, 120.201, 120.206)) {
                val dx = width / (2 * METRES_PER_LON)
                val dy = width * height / (360 * 2 * METRES_PER_LAT)
                val view = GeoBounds(lon - dx, 30.25 - dy, lon + dx, 30.25 + dy)
                val keys = visibleTileKeys(view, width, detail = 3, dark = false)
                assertTrue(keys.size in 1..24)
                assertEquals(keys.size, keys.toSet().size)
                assertEquals(keys.map { it.tx }.distinct().size * keys.map { it.ty }.distinct().size, keys.size)
                assertTrue(keys.first().bounds().contains(GeoPoint(view.west, view.south)))
                assertTrue(keys.last().bounds().contains(GeoPoint(view.east, view.north)))
            }
        }
    }

    @Test
    fun indexedGraphDistanceAndNearestAvoidOverflowAndRespectRadius() {
        val magic = 0x48424332
        val lon0 = 120_200_000
        val lat0 = 30_250_000
        val lon1 = 120_202_000 // ~192.4 m east
        val lat1 = 30_251_000 // ~110.85 m north -> ~222 m diagonal
        val tx = kotlin.math.floor((lon0 / 1e6) * 200).toInt()
        val ty = kotlin.math.floor((lat0 / 1e6) * 200).toInt()
        val tileKey = (tx shl 16) or ty
        val buf = ByteBuffer.allocate(16 + 12 + 3 * 12)
        buf.putInt(magic)
        buf.putInt(1) // tileCount
        buf.putInt(2) // nodeCount
        buf.putInt(0) // edgeCount
        buf.putInt(tileKey)
        buf.putInt(0)
        buf.putInt(2)
        buf.putInt(lon0)
        buf.putInt(lat0)
        buf.putInt(0)
        buf.putInt(lon1)
        buf.putInt(lat1)
        buf.putInt(0)
        buf.putInt(0)
        buf.putInt(0)
        buf.putInt(0)
        buf.rewind()

        val graph = IndexedGraph(buf, magic)
        val p0 = graph.point(0)
        val p1 = graph.point(1)
        assertEquals(p0.distanceTo(p1), graph.distance(0, 1), 1e-6)
        assertEquals(p0.distanceTo(p1), graph.distance(0, p1), 1e-6)
        assertEquals(listOf(0), graph.nearest(p0, radius = 100.0, count = 5).map { it.node })
        assertEquals(listOf(0, 1), graph.nearest(p0, radius = 300.0, count = 5).map { it.node })
    }

    @Test
    fun rentalResetAdvancesOnlyTheRideLegsThatWereReturned() {
        val p = GeoPoint(120.3, 30.4)
        fun ride(name: String) =
            JourneyLeg(Place(p, "出发"), Place(p, name), TravelMode.Ride, RidePath(listOf(p), 0.0))
        val legs = listOf(ride("甲站"), ride("城际站").copy(mode = TravelMode.Rail), ride("乙站"), ride("丙站"))
        val rental = RentalRelay(100L, 0, listOf(2, 3))
        fun resetAt(name: String, following: List<String>) =
            RideTimerSnapshot(200L, 1200L, 55, targetStation = name, followingTargets = following)

        val afterFirst = checkNotNull(rental.afterReset(legs, resetAt("乙站", listOf("丙站"))))
        assertEquals(2, afterFirst.currentLeg)
        assertEquals(listOf(0), rental.returnedBefore(afterFirst))
        assertEquals(RelayProgress(1, setOf(0)), RelayProgress().completeReturned(listOf(0), legs.size))

        val afterTwo = checkNotNull(rental.afterReset(legs, resetAt("丙站", emptyList())))
        assertEquals(3, afterTwo.currentLeg)
        assertEquals(listOf(0, 2), rental.returnedBefore(afterTwo))

        val midRide = checkNotNull(afterTwo.afterReset(legs, resetAt("丙站", emptyList()).copy(startedElapsedMs = 300L)))
        assertTrue(afterTwo.returnedBefore(midRide).isEmpty())
        assertNull(rental.afterReset(legs, resetAt("乙站", listOf("另一路线站点"))))
    }

    @Test
    fun rentalResetKeepsSameNameOccurrencesSeparateAfterManualCompletion() {
        val p = GeoPoint(120.3, 30.4)
        fun ride(name: String) =
            JourneyLeg(Place(p, "出发"), Place(p, name), TravelMode.Ride, RidePath(listOf(p), 0.0))
        val first = ride("甲站")
        val legs = listOf(first, ride("乙站"), first)
        val manual = RelayProgress(1, setOf(0))
        val following = manual.followingRentalLegs(legs, currentLeg = 0)
        assertEquals(listOf(1, 2), following)
        val rental = RentalRelay(100L, 0, following)
        val timer = RideTimerSnapshot(200L, 1200L, 55, targetStation = "乙站", followingTargets = listOf("甲站"))
        val updated = checkNotNull(rental.afterReset(legs, timer))
        assertEquals(listOf(0), rental.returnedBefore(updated))
        assertEquals(manual, manual.completeReturned(rental.returnedBefore(updated), legs.size))
        assertEquals(listOf(2), updated.followingLegs)
    }

    @Test
    fun streetTileDetailAlignsWithZoomBandBoundaries() {
        // Widths inside band 9 (512..1023 m) must share detail=4 rather than splitting at 800 m.
        for (width in listOf(600.0, 800.0, 950.0, 1020.0)) {
            assertEquals(9, streetZoomBand(width))
            assertEquals(4, streetDetailForWidth(width))
        }
        // Widths inside band 12 (4096..8191 m) must share detail=2 rather than splitting at 5000 m.
        for (width in listOf(4200.0, 5000.0, 7500.0)) {
            assertEquals(12, streetZoomBand(width))
            assertEquals(2, streetDetailForWidth(width))
        }
        assertEquals(3, streetDetailForBand(10))
        assertEquals(3, streetDetailForBand(11))

        val view = GeoBounds(120.195, 30.245, 120.205, 30.265)
        val autoKeys = visibleTileKeys(view, 900.0, dark = false)
        assertTrue(autoKeys.isNotEmpty())
        assertTrue(autoKeys.all { it.detail == streetDetailForBand(it.zoomBand) })
    }

    @Test
    fun stationOverviewFindsNearestWithinBoundAndResolves2DCollisions() {
        val anchor = GeoPoint(120.40, 30.40)
        // Two co-located stations per city form terminal clusters (count = 2 -> radiusDp = 9),
        // requiring (9 + 9 + 2) * scale = 20 m separation at scale = 1.0 (band 0).
        val hzCenter =
            listOf(
                Station("hz:center1", "中心杭1", "杭州", anchor, null, false, "", "", false),
                Station("hz:center2", "中心杭2", "杭州", anchor, null, false, "", "", false),
            )
        val hnCenter =
            listOf(
                Station("hn:center1", "中心海1", "海宁", anchor, null, false, "", "", false),
                Station("hn:center2", "中心海2", "海宁", anchor, null, false, "", "", false),
            )
        fun clusterStations(prefix: String, centerLon: Double): List<Station> =
            List(150) { i ->
                Station(
                    "$prefix:$i",
                    "$prefix$i",
                    "杭州",
                    GeoPoint(centerLon, anchor.lat),
                    null,
                    false,
                    "",
                    "",
                    false,
                )
            }
        // Keep each flank wider apart than the 36 m tile grouping span.
        val eastFlank = clusterStations("hz:east", anchor.lon + 40.0 / METRES_PER_LON)
        val westFlank = clusterStations("hz:west", anchor.lon - 40.0 / METRES_PER_LON)
        val inactive =
            Station(
                "hz:off",
                "停用",
                "杭州",
                GeoPoint(anchor.lon + 5.0 / METRES_PER_LON, anchor.lat),
                null,
                false,
                "",
                "",
                true,
            )
        val allStations = hzCenter + hnCenter + listOf(inactive) + eastFlank + westFlank
        val overview = StationOverview(allStations)

        val probes =
            listOf(
                anchor,
                GeoPoint(anchor.lon + 20.0 / METRES_PER_LON, anchor.lat + 25.0 / METRES_PER_LAT),
                GeoPoint(120.10, 30.20),
            )
        for (probe in probes) {
            val expected = overview.active.minOf { it.point.distanceTo(probe) }
            assertEquals(expected, overview.nearestDistance(probe)!!, 1e-6)
            assertEquals(expected, overview.nearestDistance(probe, expected)!!, 1e-6)
            if (expected > 1.0) assertNull(overview.nearestDistance(probe, expected - 0.5))
        }
        assertNull(StationOverview(listOf(inactive)).nearestDistance(anchor, 50_000.0))

        // The flanks block the east/west axes when the center bubble first clears the overlap.
        // The nearest available spot lies on the north/south axis.
        val bandZero = overview.level(StationOverview.band(1.0))
        val visible =
            bandZero.visible(GeoBounds(anchor.lon - 0.01, anchor.lat - 0.01, anchor.lon + 0.01, anchor.lat + 0.01))
        val displacedCenter = visible.single { it.marker.city == "海宁" }
        assertTrue(kotlin.math.abs(displacedCenter.position.lat - anchor.lat) > 0.0)
        assertEquals(anchor.lon, displacedCenter.position.lon, 1e-9)
        assertEquals(overview.level(StationOverview.band(1024.0)), overview.initialLevel)
    }

    @Test
    fun cityMapLabelsQueryPushesCityFilterBeforeLimitAndRailSelectionExpandsAwayFromStation() {
        val unfiltered = labelsQuery(null)
        val filtered = labelsQuery("海宁")
        assertFalse(unfiltered.contains("p.city=?"))
        assertTrue(filtered.contains("AND p.city=?"))
        assertTrue(filtered.indexOf("p.city=?") < filtered.indexOf("ORDER BY priority DESC,id LIMIT ?"))

        assertTrue(selectNearbyRailStations(doubleArrayOf()).isEmpty())
        // Already at a rail station (20 m <= 150 m): stick to that single primary station.
        assertEquals(listOf(0), selectNearbyRailStations(doubleArrayOf(20.0, 500.0, 800.0)))
        // A longer cycling connection still contributes fares for its closest rail station.
        assertEquals(listOf(1), selectNearbyRailStations(doubleArrayOf(4500.0, 2642.8, 3300.0)))
        // Mid-block between lines (> 150 m): pick up to 3 nearby rail stations sorted by distance.
        assertEquals(
            listOf(1, 3, 4),
            selectNearbyRailStations(doubleArrayOf(1500.0, 400.0, 950.0, 650.0, 700.0)),
        )
    }

    @Test
    fun delimitedTokenMatchersMatchSplitSemanticsAndAvoidCrossTokenBleed() {
        val sample = "西湖区|灵隐寺|lingyinsi|lys|"
        assertTrue(hasExactToken(sample, "灵隐寺"))
        assertTrue(hasExactToken(sample, "lys"))
        assertFalse(hasExactToken(sample, "灵隐"))
        assertFalse(hasExactToken(sample, "寺|ling"))

        assertTrue(hasPrefixToken(sample, "灵隐"))
        assertTrue(hasPrefixToken(sample, "ling"))
        assertFalse(hasPrefixToken(sample, "隐寺"))

        assertTrue(hasNearToken(sample, "灵隐伺"))
        assertTrue(hasNearToken(sample, "lingyins"))
        // Adjacent characters separated by '|' must never be treated as a single token match.
        assertFalse(hasNearToken("ab|cd", "bc"))
        assertFalse(hasNearToken("灵隐|西湖", "隐西"))
        assertTrue(nearName("灵隐伺", "西湖区灵隐寺"))

        val nearSql = nearestPlaceQuery()
        assertTrue(nearSql.startsWith("SELECT $PLACE_COLUMNS FROM places p WHERE "))
        assertFalse(nearSql.contains("ORDER BY"))
        assertFalse(nearSql.contains("LIMIT"))
    }

    @Test
    fun workspacePoolReusesReleasedInstancesEvenAfterInterruptions() {
        val pool = WorkspacePool(nodeCount = 1025, maxRetained = 2)
        val first = pool.withWorkspace { ws ->
            ws.queue.add(1, 2.0, 3.0)
            ws.pages.set(512, 4.0, 1)
            ws
        }
        // Released workspace has an empty frontier queue and is reused next.
        assertEquals(0, first.queue.size)
        val reused = pool.withWorkspace { ws ->
            assertSame(first, ws)
            ws.reset()
            assertEquals(Double.POSITIVE_INFINITY, ws.pages.cost(512), 0.0)
            ws
        }
        assertSame(first, reused)

        // Nested/concurrent acquires spill cleanly beyond maxRetained without deadlock or aliasing.
        val a = pool.acquire()
        val b = pool.acquire()
        val c = pool.acquire()
        assertNotSame(a, b)
        assertNotSame(b, c)
        lateinit var interrupted: SearchWorkspace
        assertThrows(InterruptedException::class.java) {
            pool.withWorkspace(reuse = null) { ws ->
                interrupted = ws
                ws.queue.add(7, 1.0, 1.0)
                throw InterruptedException("cancelled")
            }
        }
        pool.release(a)
        pool.release(b)
        pool.release(c)
        // The interrupted search had already returned one workspace to the two-slot pool.
        assertSame(a, pool.acquire())
        val recycled = pool.acquire()
        assertSame(interrupted, recycled)
        assertEquals(0, recycled.queue.size)
        val overflow = pool.acquire()
        assertNotSame(b, overflow)
        assertNotSame(c, overflow)
    }

    @Test
    fun locationPollingRespectsIndoorCooldownAndFreshPrecisionBounds() {
        val sec = 1_000_000_000L
        assertTrue(shouldPollLocation(lastPollElapsedNs = null, nowElapsedNs = 100 * sec, fixAgeNs = null, errorMetres = null))
        assertFalse(shouldPollLocation(lastPollElapsedNs = 80 * sec, nowElapsedNs = 100 * sec, fixAgeNs = 10 * sec, errorMetres = 50f))
        // Recent usable indoor fix (~100 m) inside the 45 s cooldown avoids immediate GPS spin-up.
        assertFalse(shouldPollLocation(lastPollElapsedNs = 80 * sec, nowElapsedNs = 100 * sec, fixAgeNs = 10 * sec, errorMetres = 100f))
        // Same indoor fix once 45 s cooldown elapses can look for a sharper GPS fix again.
        assertTrue(shouldPollLocation(lastPollElapsedNs = 50 * sec, nowElapsedNs = 100 * sec, fixAgeNs = 10 * sec, errorMetres = 100f))
        // Coarse >150 m or stale (>120 s) fixes still trigger polling immediately.
        assertTrue(shouldPollLocation(lastPollElapsedNs = 90 * sec, nowElapsedNs = 100 * sec, fixAgeNs = 10 * sec, errorMetres = 200f))
        assertTrue(shouldPollLocation(lastPollElapsedNs = 90 * sec, nowElapsedNs = 100 * sec, fixAgeNs = 130 * sec, errorMetres = 50f))
    }

    @Test
    fun relaySyncSurvivesFareComparisonAndPendingRestoreBeforeReset() {
        val p = GeoPoint(120.3, 30.4)
        fun ride(name: String) =
            JourneyLeg(Place(p, "出发"), Place(p, name), TravelMode.Ride, RidePath(listOf(p), 500.0))
        val dock = Station("dock", "乙站", "杭州", p, null, false, "", "", false)
        val plan0 =
            Journey(
                Place(p, "出发"),
                Place(p, "终点"),
                dock,
                listOf(ride("甲站"), ride("城际").copy(mode = TravelMode.Rail), ride("乙站")),
                fare = 0,
            )
        val tracked = BoundRentalRelay(
            fare = 0,
            routeKey = plan0.relayRouteKey(),
            relay = RentalRelay(100L, 0, listOf(2)),
        )
        val initialTimer =
            RideTimerSnapshot(100L, 1000L, 55, targetStation = "甲站", followingTargets = listOf("乙站"))

        // Before LifecycleResumeEffect restores timerStore, pending restore must not clear saved relay.
        assertEquals(
            RentalSyncResult.Waiting,
            syncRentalRelay(tracked, timer = null, timerLoaded = false, plan0, RelayProgress()),
        )
        // After rotation while the route plan is still computing, active timer preserves the relay binding.
        assertEquals(
            RentalSyncResult.Waiting,
            syncRentalRelay(tracked, initialTimer, timerLoaded = true, ownerPlan = null, RelayProgress()),
        )

        // Reset triggered from notification while viewing another fare still advances the owning fare=0 plan.
        val resetTimer =
            RideTimerSnapshot(200L, 2000L, 55, targetStation = "乙站", followingTargets = emptyList())
        val synced =
            syncRentalRelay(tracked, resetTimer, timerLoaded = true, plan0, RelayProgress())
                as RentalSyncResult.Active
        assertEquals(0, synced.bound.fare)
        assertEquals(2, synced.bound.relay.currentLeg)
        assertEquals(listOf(0), synced.returnedLegs)
        assertEquals(emptyList<String>(), synced.followingTargets)

        // Stopping the timer once loaded cleanly clears the bound relay.
        assertEquals(
            RentalSyncResult.Cleared,
            syncRentalRelay(tracked, timer = null, timerLoaded = true, plan0, RelayProgress()),
        )

        // Saver encoders round-trip populated and empty states cleanly.
        val otherKey = plan0.copy(fare = 4).relayRouteKey()
        assertNotEquals(tracked.routeKey, otherKey)
        val progressMap = mapOf(
            tracked.routeKey to RelayProgress(2, setOf(0, 1)),
            otherKey to RelayProgress(null, setOf(0)),
        )
        assertEquals(progressMap, decodeRelayMap(encodeRelayMap(progressMap)))
        assertTrue(decodeRelayMap(encodeRelayMap(emptyMap())).isEmpty())
        assertEquals(tracked, decodeBoundRelay(encodeBoundRelay(tracked)))
        assertNull(decodeBoundRelay(emptyList()))
    }

    @Test
    fun relayRestoreRejectsReplannedRoutesAndOutOfRangeLegs() {
        val p = GeoPoint(120.3, 30.4)
        val start = Place(p, "出发")
        fun ride(name: String, id: String) =
            JourneyLeg(start, Place(p, name, id), TravelMode.Ride, RidePath(listOf(p), 500.0))
        val dock = Station("s2", "乙站", "杭州", p, null, false, "", "", false)
        val first = ride("甲站", "s1")
        val transfer = ride("步行换站", "s0").copy(mode = TravelMode.Transfer)
        val last = ride("乙站", "s2")
        val original = Journey(start, Place(p, "终点"), dock, listOf(first, transfer, last))
        val tracked = BoundRentalRelay(0, original.relayRouteKey(), RentalRelay(100L, 0, listOf(2)))
        val restored = checkNotNull(decodeBoundRelay(encodeBoundRelay(tracked)))
        val timer = RideTimerSnapshot(100L, 1000L, 55, targetStation = "甲站", followingTargets = listOf("乙站"))
        val resetTimer = timer.copy(startedElapsedMs = 200L, targetStation = "乙站", followingTargets = emptyList())

        val sameRoute = original.copy(legs = original.legs.toList())
        assertTrue(syncRentalRelay(restored, timer, true, sameRoute, RelayProgress()) is RentalSyncResult.Active)
        val shorter = original.copy(legs = listOf(first, ride("丙站", "s3")))
        val sameNames = original.copy(legs = listOf(first, transfer, ride("乙站", "s4")))
        for (newPlan in listOf(shorter, sameNames)) {
            assertEquals(RentalSyncResult.Cleared, syncRentalRelay(restored, timer, true, newPlan, RelayProgress()))
            assertEquals(RentalSyncResult.Cleared, syncRentalRelay(restored, resetTimer, true, newPlan, RelayProgress()))
        }
        val invalidIndex = restored.copy(relay = restored.relay.copy(followingLegs = listOf(3)))
        assertEquals(RentalSyncResult.Cleared, syncRentalRelay(invalidIndex, resetTimer, true, original, RelayProgress()))
    }

    @Test
    fun walkOnlyZeroFareJourneyDoesNotShowReturnPin() {
        val p = GeoPoint(120.3, 30.4)
        val dock = Station("dock", "站点", "杭州", p, null, false, "", "", false)
        val walkOnly =
            Journey(
                Place(p, "起"),
                Place(p, "终"),
                dock,
                listOf(JourneyLeg(Place(p, "起"), Place(p, "终"), TravelMode.Walk, RidePath(listOf(p), 200.0))),
                fare = 0,
            )
        assertFalse(shouldShowReturnPin(walkOnly))

        val rideTrip =
            walkOnly.copy(
                legs =
                    listOf(
                        JourneyLeg(Place(p, "起"), dock.asPlace(), TravelMode.Ride, RidePath(listOf(p), 800.0))
                    )
            )
        assertTrue(shouldShowReturnPin(rideTrip))
    }

    @Test
    fun layerKeyBucketsAspectRatioAndExpandsOnlyCompleteCachedBorders() {
        val center = GeoPoint(120.20, 30.25)
        // Small viewport height changes within the same 0.25 aspect bucket reuse cached street labels.
        assertEquals(
            LayerKey.forStreetView(center, 1200.0, 0.52),
            LayerKey.forStreetView(center, 1500.0, 0.74),
        )
        assertNotEquals(
            LayerKey.forStreetView(center, 1200.0, 0.74),
            LayerKey.forStreetView(center, 1200.0, 0.76),
        )

        val base = StreetTileKey(tx = 10, ty = 20, zoomBand = 10, detail = 3, dark = false)
        val wanted =
            listOf(
                base,
                base.copy(tx = 11),
                base.copy(ty = 21),
                base.copy(tx = 11, ty = 21),
            )
        val ring = ringPrefetchKeys(wanted)
        assertEquals(12, ring.size)
        assertEquals(12, ring.toSet().size)
        assertTrue(ring.none { it in wanted })

        val cached = wanted.toMutableSet()
        // Partial west column must NOT expand so the stitched grid remains a full rectangle.
        cached.add(base.copy(tx = 9, ty = 20))
        assertEquals(wanted, expandCachedTileKeys(wanted, cached::contains))
        // Completing the west column and east column expands horizontally to 4x2 = 8 tiles.
        cached.add(base.copy(tx = 9, ty = 21))
        cached.add(base.copy(tx = 12, ty = 20))
        cached.add(base.copy(tx = 12, ty = 21))
        val expanded = expandCachedTileKeys(wanted, cached::contains)
        assertEquals(8, expanded.size)
        assertEquals(9, expanded.first().tx)
        assertEquals(20, expanded.first().ty)
        assertEquals(12, expanded.last().tx)
        assertEquals(21, expanded.last().ty)
    }

    @Test
    fun stationMarkerWindowReusesCachedListsAcrossSmallPans() {
        fun st(id: String, lon: Double, lat: Double) =
            Station(id, id, "杭州", GeoPoint(lon, lat), null, false, "", "", false)
        val overview =
            StationOverview(
                listOf(
                    st("s1", 120.10, 30.20),
                    st("s2", 120.20, 30.25),
                    st("s3", 120.30, 30.30),
                )
            )
        val level = overview.level(StationOverview.band(5.0))
        val window = StationOverview.MarkerWindow()
        val view1 = GeoBounds(120.16, 30.22, 120.24, 30.28)
        val (all1, displaced1) = window.query(level, view1, padMetres = 20.0)
        // Small pan inside the overscanned bounds reuses exact cached list references (zero alloc).
        val view2 = GeoBounds(120.17, 30.23, 120.25, 30.29)
        val (all2, displaced2) = window.query(level, view2, padMetres = 20.0)
        assertSame(all1, all2)
        assertSame(displaced1, displaced2)

        // Panning past the overscan boundary refreshes the cached window.
        val view3 = GeoBounds(120.26, 30.27, 120.34, 30.33)
        val (all3, _) = window.query(level, view3, padMetres = 20.0)
        assertNotSame(all1, all3)
        assertTrue(all3.any { it.marker.single?.id == "s3" })

        val (clearedAll, clearedDisplaced) = window.query(null, view3, padMetres = 20.0)
        assertTrue(clearedAll.isEmpty())
        assertTrue(clearedDisplaced.isEmpty())
    }

    @Test
    fun splitRidePathAtMatchesFullMeasuredDistancesAcrossSplices() {
        val shape =
            List(40) { i ->
                GeoPoint(120.10 + i * 0.002, 30.25 + (i % 3) * 0.0005)
            }
        val route = measured(shape)
        val pivotIdx = 16
        val pivotMetres = shape.take(pivotIdx + 1).zipWithNext { a, b -> a.distanceTo(b) }.sum()
        val pivot = shape[pivotIdx]
        val via = GeoPoint(pivot.lon, pivot.lat + 0.002)
        val incoming = measured(listOf(pivot, GeoPoint(pivot.lon + 0.0005, pivot.lat + 0.001), via))
        val outgoing = measured(listOf(via, GeoPoint(pivot.lon - 0.0005, pivot.lat + 0.001), pivot))

        val (first, second) =
            checkNotNull(
                trySplitRidePathAt(route, pivotIdx, pivotMetres, limit = 12_000.0, incoming, outgoing)
            )
        assertEquals(measured(first.points).metres, first.metres, 1e-8)
        assertEquals(measured(second.points).metres, second.metres, 1e-8)
        assertNull(trySplitRidePathAt(route, pivotIdx, pivotMetres, limit = first.metres - 1.0, incoming, outgoing))
        val earlyIndex = 2
        val earlyMetres = measured(shape.take(earlyIndex + 1)).metres
        val earlyPivot = shape[earlyIndex]
        val earlyVia = earlyPivot.copy(lat = earlyPivot.lat + 0.002)
        val earlyIn = measured(listOf(earlyPivot, earlyVia))
        val earlyOut = measured(listOf(earlyVia, earlyPivot))
        assertTrue(earlyMetres - earlyOut.metres < 1000.0)
        assertNull(
            trySplitRidePathAt(
                route,
                earlyIndex,
                earlyMetres,
                limit = 12_000.0,
                earlyIn,
                earlyOut,
            )
        )
    }

    @Test
    fun rideTimerButtonAllowsSwitchingToAnotherRouteButHidesOnBoundRoute() {
        assertEquals("开始免费计时", rideTimerButtonLabel(timerRunning = false, timerBoundToRoute = false))
        assertEquals("开始免费计时", rideTimerButtonLabel(timerRunning = false, timerBoundToRoute = true))
        assertEquals("切换计时到此段", rideTimerButtonLabel(timerRunning = true, timerBoundToRoute = false))
        assertNull(rideTimerButtonLabel(timerRunning = true, timerBoundToRoute = true))
    }

    @Test
    fun segmentBlocksRingsHandlesZeroOneTwoAndManyIntersections() {
        val triangle = arrayOf(intArrayOf(0, 0, 100, 0, 0, 100))
        // 0 cuts with both endpoints on triangle boundary -> midpoint strictly inside -> true.
        assertTrue(segmentBlocksRings(triangle, 50, 0, 0, 50))
        // 1 cut: (-10, 0) outside to (50, 50) on hypotenuse crosses x=0 once -> second sub-segment inside -> true.
        assertTrue(segmentBlocksRings(triangle, -10, 0, 50, 50))
        // 1 cut grazing vertex/hypotenuse while staying completely outside -> false.
        assertFalse(segmentBlocksRings(triangle, 60, 60, 120, -20))

        // Concave comb polygon testing 0, 2, and >8 edge intersections without List/Double boxing.
        val comb =
            arrayOf(
                intArrayOf(
                    0, 0,
                    100, 0,
                    100, 100,
                    80, 100,
                    80, 20,
                    60, 20,
                    60, 100,
                    40, 100,
                    40, 20,
                    20, 20,
                    20, 100,
                    0, 100,
                )
            )
        assertFalse(segmentBlocksRings(comb, -10, 110, 110, 110))
        assertTrue(segmentBlocksRings(comb, -10, 60, 110, 60))
        assertTrue(segmentBlocksRings(comb, -5, 50, 25, 50))
        assertFalse(segmentBlocksRings(comb, 25, 50, 35, 50))
    }

    @Test
    fun buildLatinQueryAndFinishTargetsMatchPreviousSemantics() {
        val map = mapOf('西' to "xi", '湖' to "hu")
        assertEquals("xi1a", buildLatinQuery("西1a", map::get))
        assertEquals("xihu广场", buildLatinQuery("西湖广场", map::get))
        assertEquals("", buildLatinQuery("", map::get))

        val candidates = listOf(IndexedGraph.Candidate(10, 25.0), IndexedGraph.Candidate(20, 40.0))
        val mergedReplace = collectFinishTargets(candidates, extraNode = 10, extraGap = 5.0)
        assertArrayEquals(intArrayOf(10, 20), mergedReplace.nodes)
        assertArrayEquals(doubleArrayOf(5.0, 40.0), mergedReplace.gaps, 0.0)

        val mergedAppend = collectFinishTargets(candidates, extraNode = 30, extraGap = 12.0)
        assertArrayEquals(intArrayOf(10, 20, 30), mergedAppend.nodes)
        assertArrayEquals(doubleArrayOf(25.0, 40.0, 12.0), mergedAppend.gaps, 0.0)

        val empty = collectFinishTargets(emptyList())
        assertEquals(0, empty.nodes.size)
        assertEquals(0, empty.gaps.size)
    }
}
