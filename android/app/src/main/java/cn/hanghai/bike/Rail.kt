package cn.hanghai.bike

import android.content.res.AssetManager
import java.util.PriorityQueue
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

data class TrainSection(val line: String, val stops: Int, val seconds: Int, val direction: String)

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

    fun fare(from: Int, to: Int) = fares[from * stations.size + to].toInt()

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

    private fun candidates(origin: Place, destination: Place, budget: Int): List<Option> {
        fun access(p: Place, s: Place): Int {
            val metres = p.point.distanceTo(s.point)
            return (minOf(metres * 1.25 / 75, 4 + metres * 1.28 / BIKE_METRES_PER_MINUTE) * 60)
                .roundToInt()
        }
        val entry = stations.map { access(origin, it) }
        val exit = stations.map { access(destination, it) }
        val best = mutableMapOf<Int, MutableList<Option>>()
        for (from in stations.indices) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val tree = tree(from)
            for (to in stations.indices) {
                val price = fare(from, to)
                if (price !in 1..budget) continue
                val rail = tree.cost[tree.best[to]]
                if (rail == Int.MAX_VALUE) continue
                val seconds = entry[from] + exit[to] + rail + 420
                val list = best.getOrPut(price) { mutableListOf() }
                if (list.size == 2 && seconds >= list.last().seconds) continue
                val option = Option(from, to, price, seconds)
                list.add(option)
                list.sortBy { it.seconds }
                if (list.size > 2) list.removeAt(2)
            }
        }
        val front = mutableListOf<Option>()
        for (list in best.toSortedMap().values) {
            if (front.isEmpty() || list.first().seconds < front.last().seconds)
                front.add(list.first())
        }
        if (front.isEmpty()) return emptyList()
        val tiers = listOf(front.first(), front[front.size / 2], front.last()).distinct()
        return tiers.flatMap { best.getValue(it.fare) }
    }

    private fun legs(from: Int, to: Int): List<JourneyLeg> {
        val t = tree(from)
        val path =
            generateSequence(t.best[to]) { t.parent[it].takeIf { n -> n >= 0 } }
                .toList()
                .asReversed()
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

    fun alternatives(
        base: Journey,
        budget: Int,
        planner: JourneyPlanner,
        catalog: Catalog,
    ): List<Journey> {
        if (budget < 2 || base.origin.point.distanceTo(base.destination.point) < 800)
            return emptyList()
        val before = mutableMapOf<Int, List<JourneyLeg>>()
        val after = mutableMapOf<Int, List<JourneyLeg>>()
        val choices =
            candidates(base.origin, base.destination, budget).map { opt ->
                val first =
                    before.getOrPut(opt.from) {
                        planner.railAccess(base.origin, stations[opt.from])
                    }
                val last =
                    after.getOrPut(opt.to) {
                        planner.railAccess(stations[opt.to], base.destination)
                    }
                val route = first + legs(opt.from, opt.to) + last
                val lastBike = route.lastOrNull { it.mode == TravelMode.Ride }?.to?.stationId
                Journey(
                    base.origin,
                    base.destination,
                    catalog.byId[lastBike] ?: base.returnStation,
                    route,
                    opt.fare,
                )
            }
        val sorted =
            choices
                .groupBy { it.fare }
                .toSortedMap()
                .values
                .map { group -> group.minWith(compareBy({ it.hasEstimates }, { it.minutes })) }
        val result = mutableListOf<Journey>()
        for (r in sorted) {
            if (
                result.none { old ->
                    (!old.hasEstimates || r.hasEstimates) && old.minutes <= r.minutes
                }
            )
                result.add(r)
        }
        return result
    }
}

private fun JSONArray.rows() = List(length()) { getJSONArray(it) }

private fun JSONArray.ints() = List(length()) { getInt(it) }
