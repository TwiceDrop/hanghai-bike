package cn.hanghai.bike

import android.content.res.AssetManager
import java.util.PriorityQueue
import kotlin.math.hypot

const val METRES_PER_LON = 96_200.0
const val METRES_PER_LAT = 110_850.0

data class GeoPoint(val lon: Double, val lat: Double) {
    fun distanceTo(other: GeoPoint): Double =
        hypot((lon - other.lon) * METRES_PER_LON, (lat - other.lat) * METRES_PER_LAT)
}

data class Station(
    val id: String,
    val name: String,
    val city: String,
    val point: GeoPoint,
    val number: String?,
    val checked: Boolean,
    val date: String,
    val address: String,
    val inactive: Boolean,
) {
    val displayName: String
        get() =
            when (id) {
                "hn:500000239" -> "海宁高铁西站 B"
                "hn:500000240" -> "海宁高铁西站 A"
                "hn:500000317" -> "南大街南（海宁侧）"
                else -> name
            }

    fun matches(query: String): Boolean =
        displayName.contains(query, true) ||
            name.contains(query, true) ||
            number.orEmpty().contains(query, true) ||
            address.contains(query, true)
}

class Catalog
private constructor(
    val stations: List<Station>,
    val transfer: Pair<Station, Station>,
    val example: Pair<Station, Station>,
) {
    val byId = stations.associateBy(Station::id)

    companion object {
        fun load(assets: AssetManager): Catalog {
            val input = java.nio.ByteBuffer.wrap(assets.open("stations.idx").use { it.readBytes() })
            require(input.int == 0x48535431)
            fun text(): String = ByteArray(input.int).also(input::get).decodeToString()
            val stations =
                List(input.int) {
                    val id = text()
                    val name = text()
                    val city = text()
                    val number = text().ifEmpty { null }
                    val date = text()
                    val address = text()
                    Station(
                        id,
                        name,
                        city,
                        GeoPoint(input.double, input.double),
                        number,
                        input.get().toInt() != 0,
                        date,
                        address,
                        input.get().toInt() != 0,
                    )
                }
            val byId = stations.associateBy(Station::id)
            fun pair() = byId.getValue(text()) to byId.getValue(text())
            return Catalog(stations, pair(), pair())
        }
    }
}

data class GeoBounds(val west: Double, val south: Double, val east: Double, val north: Double) {
    fun contains(point: GeoPoint) = point.lon in west..east && point.lat in south..north

    companion object {
        fun enclosing(points: List<GeoPoint>): GeoBounds =
            GeoBounds(
                points.minOf { it.lon },
                points.minOf { it.lat },
                points.maxOf { it.lon },
                points.maxOf { it.lat },
            )
    }
}

data class RidePath
@JvmOverloads
constructor(val points: List<GeoPoint>, val metres: Double, val straightLine: Boolean = false) {
    companion object {
        fun unverified(from: GeoPoint, to: GeoPoint) =
            RidePath(listOf(from, to), from.distanceTo(to), straightLine = true)
    }
}

class RoadNetwork
private constructor(private val graph: IndexedGraph, internal val campuses: CampusAreas) {
    private data class QueueItem(val node: Int, val score: Double, val cost: Double)

    // Nodes are spatially sorted. Allocate search state only for the pages reached in this ride.
    private class SearchPage {
        val costs = DoubleArray(1024) { Double.POSITIVE_INFINITY }
        val previous = IntArray(1024) { -1 }
    }

    private fun point(id: Int) = graph.point(id)

    private fun distance(a: Int, b: Int) = point(a).distanceTo(point(b))

    @JvmOverloads
    fun ride(
        origin: GeoPoint,
        destination: GeoPoint,
        maxVisited: Int = Int.MAX_VALUE,
        arrivalRoad: GeoPoint? = null,
    ): RidePath? {
        fun candidates(p: GeoPoint) = graph.nearest(p, 260.0, 5) { !campuses.blocks(p, it) }
        val starts = candidates(origin)
        val finishes = candidates(destination).associate { it.node to it.gap }.toMutableMap()
        if (arrivalRoad != null && !campuses.blocks(arrivalRoad, destination)) {
            graph.nearest(arrivalRoad, 1.0, 1).firstOrNull()?.let {
                finishes[it.node] = point(it.node).distanceTo(destination)
            }
        }
        if (starts.isEmpty() || finishes.isEmpty()) return null

        val pages = arrayOfNulls<SearchPage>((graph.nodeCount + 1023) ushr 10)
        fun page(node: Int): SearchPage {
            val index = node ushr 10
            return pages[index] ?: SearchPage().also { pages[index] = it }
        }
        val queue = PriorityQueue(compareBy(QueueItem::score))
        for (start in starts) {
            val cost = start.gap * 3.0
            page(start.node).costs[start.node and 1023] = cost
            queue.add(QueueItem(start.node, cost + point(start.node).distanceTo(destination), cost))
        }

        val weights = doubleArrayOf(1.0, 1.0, 1.10, 1.35, 1.48)
        var best = Double.POSITIVE_INFINITY
        var end = -1
        var visited = 0
        while (queue.isNotEmpty()) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val item = queue.remove()
            if (item.score >= best) break
            if (item.cost != page(item.node).costs[item.node and 1023]) continue
            if (++visited > maxVisited) return null
            val finishGap = finishes[item.node]
            if (finishGap != null && item.cost + finishGap * 3.0 < best) {
                best = item.cost + finishGap * 3.0
                end = item.node
            }
            for (edge in graph.edgeStart(item.node) until graph.edgeStart(item.node + 1)) {
                val packed = graph.edge(edge)
                val candidate = packed ushr 3
                val cost = item.cost + distance(item.node, candidate) * weights[packed and 7]
                val bucket = page(candidate)
                val slot = candidate and 1023
                if (cost < bucket.costs[slot]) {
                    bucket.costs[slot] = cost
                    bucket.previous[slot] = item.node
                    queue.add(
                        QueueItem(candidate, cost + point(candidate).distanceTo(destination), cost)
                    )
                }
            }
        }
        if (end < 0) return null
        val points = ArrayList<GeoPoint>()
        var node = end
        while (node != -1) {
            points.add(point(node))
            node = page(node).previous[node and 1023]
        }
        points.reverse()
        if (points.size >= 2) {
            val start = roadsidePoint(origin, points.first(), points[1])
            val finish = roadsidePoint(destination, points.last(), points[points.lastIndex - 1])
            // Two stations on one directed edge must keep their order along that edge.
            if (
                points.size > 2 ||
                    points.first().distanceTo(start) <= points.first().distanceTo(finish)
            ) {
                points[0] = start
                points[points.lastIndex] = finish
            }
        }
        return measured(points)
    }

    /** A station beside a long block can join the chosen road between its mapped vertices. */
    private fun roadsidePoint(station: GeoPoint, end: GeoPoint, next: GeoPoint): GeoPoint {
        val dx = (next.lon - end.lon) * METRES_PER_LON
        val dy = (next.lat - end.lat) * METRES_PER_LAT
        val square = dx * dx + dy * dy
        if (square == 0.0) return end
        val fraction =
            ((station.lon - end.lon) * METRES_PER_LON * dx +
                (station.lat - end.lat) * METRES_PER_LAT * dy) / square
        if (fraction <= 0.0 || fraction >= 1.0) return end
        val projection =
            GeoPoint(
                end.lon + fraction * (next.lon - end.lon),
                end.lat + fraction * (next.lat - end.lat),
            )
        return if (station.distanceTo(projection) <= 15.0 && !campuses.blocks(station, projection))
            projection
        else end
    }

    companion object {
        fun load(context: android.content.Context) =
            RoadNetwork(
                IndexedGraph(IndexedGraph.map(context, "network.bin"), 0x48424332),
                CampusAreas(context.assets),
            )

        fun load(assets: AssetManager) =
            RoadNetwork(
                IndexedGraph(
                    java.nio.ByteBuffer.wrap(assets.open("network.bin").use { it.readBytes() }),
                    0x48424332,
                ),
                CampusAreas(assets),
            )
    }
}

data class RouteLeg(val from: Station, val to: Station, val ride: RidePath?) {
    val metres: Double
        get() =
            ride?.let {
                it.metres +
                    from.point.distanceTo(it.points.first()) +
                    to.point.distanceTo(it.points.last())
            } ?: from.point.distanceTo(to.point)
}

data class RoutePlan(val origin: Station, val destination: Station, val legs: List<RouteLeg>) {
    val transfer = legs.firstOrNull { it.ride == null }
    val metres = legs.sumOf(RouteLeg::metres)
    val minutes =
        ((legs.sumOf { it.ride?.let { route -> route.metres / 235.0 } ?: 0.0 }) +
                if (transfer != null) 4 else 0)
            .toInt()
            .coerceAtLeast(1)
    val points =
        listOf(origin.point, destination.point) +
            legs.flatMap { leg ->
                listOf(leg.from.point) + leg.ride?.points.orEmpty() + leg.to.point
            }
}

class Planner(private val catalog: Catalog, private val roads: RoadNetwork) {
    // Validated southbound approach on 仰山路 for the station served from both directions.
    // This is a station access point, never a through edge between the two carriageways.
    private val serviceCentre = catalog.byId["hn:200024339"]?.point

    private fun ride(from: GeoPoint, to: GeoPoint, budget: Int) =
        roads.ride(
            from,
            to,
            budget,
            if (to == serviceCentre) GeoPoint(120.440853, 30.424178) else null,
        )

    internal fun outdoor(station: Station) =
        !station.inactive && !roads.campuses.contains(station.point)

    internal fun connector(from: GeoPoint, to: GeoPoint): RidePath? {
        if (from.distanceTo(to) < 1.0 && !roads.campuses.blocks(from, to))
            return measured(listOf(from, to))
        val ride = ride(from, to, 8000) ?: return null
        return measured(listOf(from) + ride.points + to)
    }

    internal fun between(from: GeoPoint, to: GeoPoint): RidePath? {
        val ride = ride(from, to, 80_000) ?: return estimate(from, to)
        return measured(listOf(from) + ride.points + to)
    }

    private fun estimate(from: GeoPoint, to: GeoPoint) =
        if (roads.campuses.blocks(from, to)) null else RidePath.unverified(from, to)

    @JvmOverloads
    fun plan(origin: Station, destination: Station, allowEstimates: Boolean = false): RoutePlan {
        check(origin.id != destination.id) { "请选择两个不同的站点" }
        check(!origin.inactive && !destination.inactive) { "起点或终点在底表中标为停用" }
        fun bike(from: Station, to: Station) =
            RouteLeg(
                from,
                to,
                ride(from.point, to.point, if (allowEstimates) 80_000 else Int.MAX_VALUE)
                    ?: if (allowEstimates) {
                        estimate(from.point, to.point)
                            ?: ride(from.point, to.point, Int.MAX_VALUE)
                            ?: throw NoOutdoorRoute()
                    } else error("「${from.displayName}」到「${to.displayName}」暂无可连通的离线骑行道路"),
            )
        if (origin.city == destination.city)
            return RoutePlan(origin, destination, listOf(bike(origin, destination)))

        val (before, after) =
            if (origin.city == catalog.transfer.first.city) catalog.transfer
            else catalog.transfer.second to catalog.transfer.first
        val legs = buildList {
            if (origin.id != before.id) add(bike(origin, before))
            add(RouteLeg(before, after, null))
            if (destination.id != after.id) add(bike(after, destination))
        }
        return RoutePlan(origin, destination, legs)
    }
}

internal class NoOutdoorRoute : IllegalStateException("离线路网未找到连通的校外骑行路线")
