package cn.hanghai.bike

import android.content.res.AssetManager
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

data class TrainSection(val line: String, val stops: Int, val seconds: Int, val direction: String)

private const val STATION_PAIRS_PER_FARE = 3

internal fun selectNearbyRailStations(distances: DoubleArray): List<Int> {
    if (distances.isEmpty()) return emptyList()
    var closest = 0
    for (i in 1 until distances.size) {
        if (distances[i] < distances[closest]) closest = i
    }
    val base = distances[closest]
    // Preserve a cycling connection to the closest station outside the extra-station radius.
    if (base <= 150.0 || base > 2500.0) return listOf(closest)
    val limit = minOf(maxOf(base * 1.5, base + 600.0), 2500.0)
    return distances.indices
        .filter { distances[it] <= limit }
        .sortedBy { distances[it] }
        .take(3)
}

internal val railJourneyOrder =
    compareBy<Journey>({ it.hasEstimates }, { it.minutes }, { it.travelMinutes }, { it.walkMetres })

/** One cache per itinerary and direction. Station searches run outside the map lock. */
internal class StationAccessCache(private val compute: (Int) -> List<JourneyLeg>) {
    private val tasks = ConcurrentHashMap<Int, FutureTask<List<JourneyLeg>>>()

    operator fun get(station: Int): List<JourneyLeg> {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val task = tasks.computeIfAbsent(station) { id -> FutureTask { compute(id) } }
        task.run()
        try {
            return task.get()
        } catch (e: ExecutionException) {
            val cause = e.cause ?: throw e
            // An unreachable station is definitive for this trip. A cancelled search can retry.
            if (cause !is NoOutdoorRoute) tasks.remove(station, task)
            throw cause
        }
    }
}

internal class RailNetwork(assets: AssetManager) {
    private val data = JSONObject(assets.open("rail.json").bufferedReader().use { it.readText() })
    val stations =
        data.getJSONArray("stations").rows().map {
            Place(GeoPoint(it.getDouble(1), it.getDouble(2)), it.getString(0))
        }
    private val fares =
        android.util.Base64.decode(data.getString("fares"), android.util.Base64.DEFAULT)

    private data class Service(val name: String, val stations: List<Int>, val seconds: List<Int>)

    private val services =
        data.getJSONArray("services").rows().map {
            Service(it.getString(0), it.getJSONArray(1).ints(), it.getJSONArray(2).ints())
        }

    private data class Platform(val station: Int, val service: Int, val index: Int)

    private data class Edge(val to: Int, val seconds: Int)

    private val platforms = mutableListOf<Platform>()
    private val at = List(stations.size) { mutableListOf<Int>() }
    private val edges: List<List<Edge>>

    init {
        for ((service, route) in services.withIndex()) {
            for ((index, station) in route.stations.withIndex()) {
                at[station].add(platforms.size)
                platforms.add(Platform(station, service, index))
            }
        }
        edges =
            platforms.mapIndexed { id, p ->
                buildList {
                    val route = services[p.service]
                    if (p.index > 0) add(Edge(id - 1, route.seconds[p.index - 1]))
                    if (p.index < route.stations.lastIndex)
                        add(Edge(id + 1, route.seconds[p.index]))
                    for (other in at[p.station]) if (other != id) add(Edge(other, 240))
                }
            }
    }

    fun fare(from: Int, to: Int) = fares[from * stations.size + to].toInt() and 0xff

    private data class Tree(val cost: IntArray, val parent: IntArray, val best: IntArray)

    private val trees = arrayOfNulls<Tree>(stations.size)

    @Synchronized
    private fun tree(start: Int): Tree {
        trees[start]?.let {
            return it
        }
        val parent = IntArray(platforms.size) { -1 }
        val cost = IntArray(platforms.size) { Int.MAX_VALUE }
        val queue = PriorityQueue(compareBy(Edge::seconds))
        for (p in at[start]) {
            cost[p] = 0
            queue.add(Edge(p, 0))
        }
        while (queue.isNotEmpty()) {
            val (p, now) = queue.remove()
            if (now != cost[p]) continue
            for (edge in edges[p]) {
                val sum = now + edge.seconds
                if (sum >= cost[edge.to]) continue
                cost[edge.to] = sum
                parent[edge.to] = p
                queue.add(Edge(edge.to, sum))
            }
        }
        return Tree(cost, parent, IntArray(at.size) { at[it].minBy { p -> cost[p] } }).also {
            trees[start] = it
        }
    }

    private data class Option(val from: Int, val to: Int, val fare: Int, val seconds: Int)

    fun tripFares(origin: Place, destination: Place): List<Int> {
        if (origin.point.distanceTo(destination.point) < 800) return listOf(0)
        fun nearbyStations(place: Place) =
            selectNearbyRailStations(
                DoubleArray(stations.size) { stations[it].point.distanceTo(place.point) }
            )
        val fromList = nearbyStations(origin)
        val toList = nearbyStations(destination)
        val prices = sortedSetOf(0)
        for (from in fromList) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val route = tree(from)
            for (to in toList) {
                if (from == to || route.cost[route.best[to]] == Int.MAX_VALUE) continue
                val stops = platformPath(route, to).map { platforms[it].station }.distinct()
                val fullFare = fare(from, to)
                for (i in stops.indices) {
                    for (j in i + 1 until stops.size) {
                        val price = fare(stops[i], stops[j])
                        if (price in 1..fullFare) prices.add(price)
                    }
                }
            }
        }
        return prices.toList()
    }

    private fun platformPath(tree: Tree, to: Int) =
        generateSequence(tree.best[to]) { tree.parent[it].takeIf { p -> p >= 0 } }
            .toList()
            .asReversed()

    private fun candidates(
        origin: Place,
        destination: Place,
        prices: Set<Int>,
        speedMetresPerMinute: Double = BIKE_METRES_PER_MINUTE,
    ): Map<Int, List<Option>> {
        fun access(p: Place, s: Place): Int {
            val metres = p.point.distanceTo(s.point)
            return (minOf(metres * 1.25 / 75, 4 + metres * 1.28 / speedMetresPerMinute) * 60)
                .roundToInt()
        }
        val entry = stations.map { access(origin, it) }
        val exit = stations.map { access(destination, it) }
        val byPrice = mutableMapOf<Int, MutableList<Option>>()
        // A non-negative train time cannot beat an existing pair below this access bound.
        for (from in stations.indices) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            var routes: Tree? = null
            for (to in stations.indices) {
                val price = fare(from, to)
                if (price !in prices || price == 0) continue
                val bound = entry[from] + exit[to] + 420
                val earlier = byPrice[price]
                if (
                    earlier != null &&
                        earlier.size == STATION_PAIRS_PER_FARE &&
                        bound >= earlier.last().seconds
                )
                    continue
                val tree = routes ?: tree(from).also { routes = it }
                val rail = tree.cost[tree.best[to]]
                if (rail == Int.MAX_VALUE) continue
                val seconds = bound + rail
                val best = byPrice.getOrPut(price) { mutableListOf() }
                if (best.size == STATION_PAIRS_PER_FARE && seconds >= best.last().seconds) continue
                best.add(Option(from, to, price, seconds))
                best.sortBy { it.seconds }
                if (best.size > STATION_PAIRS_PER_FARE) best.removeAt(best.lastIndex)
            }
        }
        return byPrice
    }

    private fun legs(from: Int, to: Int): List<JourneyLeg> {
        val t = tree(from)
        val path = platformPath(t, to)
        val result = mutableListOf<JourneyLeg>()
        var i = 0
        var transferSeconds = 0
        while (i < path.lastIndex) {
            val first = platforms[path[i]]
            if (platforms[path[i + 1]].service != first.service) {
                transferSeconds += t.cost[path[i + 1]] - t.cost[path[i]]
                i++
                continue
            }
            var j = i + 1
            while (j < path.lastIndex && platforms[path[j + 1]].service == first.service) j++
            val service = services[first.service]
            val last = platforms[path[j]]
            val points = (i..j).map { stations[platforms[path[it]].station].point }
            val end =
                if (first.index < last.index) service.stations.last() else service.stations.first()
            val section =
                TrainSection(
                    service.name,
                    j - i,
                    t.cost[path[j]] - t.cost[path[i]] + transferSeconds,
                    stations[end].name,
                )
            result.add(
                JourneyLeg(
                    stations[first.station],
                    stations[last.station],
                    TravelMode.Rail,
                    measured(points),
                    train = section,
                )
            )
            transferSeconds = 0
            i = j
        }
        return result
    }

    /** One journey shares the station-pair scan and its bike/walk connections across fare tiers. */
    inner class FarePlanner(
        private val origin: Place,
        private val destination: Place,
        private val timing: RentalTiming,
        private val planner: JourneyPlanner,
        private val catalog: Catalog,
        prices: List<Int>,
        private val avoided: Set<String>,
        private val base: Journey?,
    ) {
        constructor(
            base: Journey,
            planner: JourneyPlanner,
            catalog: Catalog,
            prices: List<Int>,
            avoided: Set<String> = emptySet(),
        ) : this(base.origin, base.destination, base.rentalTiming, planner, catalog, prices, avoided, base)

        private val options by lazy { candidates(origin, destination, prices.toSet(), timing.pace.metresPerMinute) }
        private val before = StationAccessCache { station ->
            planner.railAccess(origin, stations[station], timing, avoided)
        }
        private val after = StationAccessCache { station ->
            planner.railAccess(stations[station], destination, timing, avoided)
        }
        private val destinationStation by lazy {
            base?.returnStation ?: planner.returnStationAt(destination, avoided)
        }

        fun plan(price: Int): Journey {
            if (price == 0) return base ?: planner.plan(origin, destination, timing, avoided)
            val choices =
                options[price].orEmpty().mapNotNull { opt ->
                    val first: List<JourneyLeg>
                    val last: List<JourneyLeg>
                    try {
                        first = before[opt.from]
                        last = after[opt.to]
                    } catch (_: NoOutdoorRoute) {
                        return@mapNotNull null
                    }
                    val route = first + legs(opt.from, opt.to) + last
                    val lastBike = route.lastOrNull { it.mode == TravelMode.Ride }?.to?.stationId
                    Journey(
                        origin,
                        destination,
                        catalog.byId[lastBike] ?: destinationStation,
                        route,
                        opt.fare,
                        timing,
                    )
                }
            return choices.minWithOrNull(railJourneyOrder) ?: error("当前行程没有 ${price} 元的轨道方案")
        }
    }
}

private fun JSONArray.rows() = List(length()) { getJSONArray(it) }

private fun JSONArray.ints() = List(length()) { getInt(it) }
