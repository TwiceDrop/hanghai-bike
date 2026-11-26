package cn.hanghai.bike

import android.content.res.AssetManager
import kotlin.math.sqrt

const val METRES_PER_LON = 96_200.0
const val METRES_PER_LAT = 110_850.0

data class GeoPoint(val lon: Double, val lat: Double) {
    fun distanceTo(other: GeoPoint): Double {
        val dx = (lon - other.lon) * METRES_PER_LON
        val dy = (lat - other.lat) * METRES_PER_LAT
        return sqrt(dx * dx + dy * dy)
    }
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

internal class FinishTargets(val nodes: IntArray, val gaps: DoubleArray)

internal fun collectFinishTargets(
    candidates: List<IndexedGraph.Candidate>,
    extraNode: Int = -1,
    extraGap: Double = 0.0,
): FinishTargets {
    val hasExtra = extraNode >= 0
    val duplicate = hasExtra && candidates.any { it.node == extraNode }
    val size = candidates.size + if (hasExtra && !duplicate) 1 else 0
    if (size == 0) return FinishTargets(IntArray(0), DoubleArray(0))
    val nodes = IntArray(size)
    val gaps = DoubleArray(size)
    for (i in candidates.indices) {
        val c = candidates[i]
        nodes[i] = c.node
        gaps[i] = if (hasExtra && c.node == extraNode) extraGap else c.gap
    }
    if (hasExtra && !duplicate) {
        nodes[candidates.size] = extraNode
        gaps[candidates.size] = extraGap
    }
    return FinishTargets(nodes, gaps)
}

class RoadNetwork
private constructor(private val graph: IndexedGraph, internal val campuses: CampusAreas) {
    private val searchPool = WorkspacePool(graph.nodeCount)

    private fun point(id: Int) = graph.point(id)

    internal fun newSearch() = SearchWorkspace(graph.nodeCount)

    internal fun <T> withSearch(
        reuse: SearchWorkspace? = null,
        block: (SearchWorkspace) -> T,
    ): T = searchPool.withWorkspace(reuse, block)

    @JvmOverloads
    fun ride(
        origin: GeoPoint,
        destination: GeoPoint,
        maxVisited: Int = Int.MAX_VALUE,
        arrivalRoad: GeoPoint? = null,
        weights: DoubleArray = DEFAULT_WEIGHTS,
    ): RidePath? = ride(origin, destination, maxVisited, arrivalRoad, null, weights)

    internal fun ride(
        origin: GeoPoint,
        destination: GeoPoint,
        maxVisited: Int,
        arrivalRoad: GeoPoint?,
        reuse: SearchWorkspace?,
        weights: DoubleArray = DEFAULT_WEIGHTS,
    ): RidePath? {
        // The straight-line A* heuristic is a lower bound for every road class.
        require(weights.size == DEFAULT_WEIGHTS.size && weights.all { it.isFinite() && it >= 1.0 })
        fun candidates(p: GeoPoint) = graph.nearest(p, 260.0, 5) { !campuses.blocks(p, it) }
        val starts = candidates(origin)
        if (starts.isEmpty()) return null
        val finishCandidates = candidates(destination)
        val extraArrival =
            if (arrivalRoad != null && !campuses.blocks(arrivalRoad, destination)) {
                graph.nearest(arrivalRoad, 1.0, 1).firstOrNull()
            } else null
        val finishes =
            collectFinishTargets(
                finishCandidates,
                extraArrival?.node ?: -1,
                if (extraArrival != null) point(extraArrival.node).distanceTo(destination) else 0.0,
            )
        if (finishes.nodes.isEmpty()) return null

        val finishNodes = finishes.nodes
        val finishGaps = finishes.gaps
        return withSearch(reuse) { search ->
            search.reset()
            val pages = search.pages
            val queue = search.queue
            for (start in starts) {
                val cost = start.gap * 3.0
                pages.set(start.node, cost, -1)
                queue.add(start.node, cost, cost + graph.distance(start.node, destination))
            }
            var best = Double.POSITIVE_INFINITY
            var end = -1
            var visited = 0
            while (queue.size > 0) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                if (queue.score >= best) break
                val node = queue.node
                val current = queue.cost
                queue.remove()
                if (current != pages.cost(node)) continue
                if (++visited > maxVisited) return@withSearch null
                val finish =
                    if (finishNodes.size == 1) (if (node == finishNodes[0]) 0 else -1)
                    else finishNodes.indexOf(node)
                if (finish >= 0 && current + finishGaps[finish] * 3.0 < best) {
                    best = current + finishGaps[finish] * 3.0
                    end = node
                }
                for (edge in graph.edgeStart(node) until graph.edgeStart(node + 1)) {
                    val packed = graph.edge(edge)
                    val candidate = packed ushr 3
                    val cost = current + graph.distance(node, candidate) * weights[packed and 7]
                    if (cost < pages.cost(candidate)) {
                        pages.set(candidate, cost, node)
                        queue.add(candidate, cost, cost + graph.distance(candidate, destination))
                    }
                }
            }
            if (end < 0) return@withSearch null
            val points = ArrayList<GeoPoint>()
            var node = end
            while (node != -1) {
                points.add(point(node))
                node = pages.previous(node)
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
            measured(points)
        }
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
        private val DEFAULT_WEIGHTS = RideStyle.Standard.weights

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
        ((legs.sumOf { it.ride?.let { route -> route.metres / BIKE_METRES_PER_MINUTE } ?: 0.0 }) +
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
    internal val outdoorStations: List<Station> = catalog.stations.filter(::outdoor)

    internal fun newSearch() = roads.newSearch()

    internal fun <T> withSearch(
        reuse: SearchWorkspace? = null,
        block: (SearchWorkspace) -> T,
    ): T = roads.withSearch(reuse, block)

    private fun ride(
        from: GeoPoint,
        to: GeoPoint,
        budget: Int,
        reuse: SearchWorkspace? = null,
        style: RideStyle = RideStyle.Standard,
    ) =
        roads.ride(
            from,
            to,
            budget,
            if (to == serviceCentre) GeoPoint(120.440853, 30.424178) else null,
            reuse,
            style.weights,
        )

    internal fun outdoor(station: Station) =
        !station.inactive && !roads.campuses.contains(station.point)

    @JvmOverloads
    internal fun connector(
        from: GeoPoint,
        to: GeoPoint,
        reuse: SearchWorkspace? = null,
        style: RideStyle = RideStyle.Standard,
    ): RidePath? {
        if (from.distanceTo(to) < 1.0 && !roads.campuses.blocks(from, to))
            return measured(listOf(from, to))
        val ride = ride(from, to, 8000, reuse, style) ?: return null
        return measured(listOf(from) + ride.points + to)
    }

    @JvmOverloads
    internal fun between(
        from: GeoPoint,
        to: GeoPoint,
        reuse: SearchWorkspace? = null,
        style: RideStyle = RideStyle.Standard,
    ): RidePath? {
        val ride = ride(from, to, 80_000, reuse, style) ?: return estimate(from, to)
        return measured(listOf(from) + ride.points + to)
    }

    private fun estimate(from: GeoPoint, to: GeoPoint) =
        if (roads.campuses.blocks(from, to)) null else RidePath.unverified(from, to)

    @JvmOverloads
    fun plan(
        origin: Station,
        destination: Station,
        allowEstimates: Boolean = false,
        style: RideStyle = RideStyle.Standard,
    ): RoutePlan {
        check(origin.id != destination.id) { "请选择两个不同的站点" }
        check(!origin.inactive && !destination.inactive) { "起点或终点在底表中标为停用" }
        fun bike(from: Station, to: Station, search: SearchWorkspace) =
            RouteLeg(
                from,
                to,
                ride(
                    from.point,
                    to.point,
                    if (allowEstimates) 80_000 else Int.MAX_VALUE,
                    reuse = search,
                    style = style,
                )
                    ?: if (allowEstimates) {
                        estimate(from.point, to.point)
                            ?: ride(from.point, to.point, Int.MAX_VALUE, reuse = search, style = style)
                            ?: throw NoOutdoorRoute()
                    } else error("「${from.displayName}」到「${to.displayName}」暂无可连通的离线骑行道路"),
            )
        return withSearch { search ->
            if (origin.city == destination.city)
                return@withSearch RoutePlan(origin, destination, listOf(bike(origin, destination, search)))

            val (before, after) =
                if (origin.city == catalog.transfer.first.city) catalog.transfer
                else catalog.transfer.second to catalog.transfer.first
            val legs = buildList {
                if (origin.id != before.id) add(bike(origin, before, search))
                add(RouteLeg(before, after, null))
                if (destination.id != after.id) add(bike(after, destination, search))
            }
            RoutePlan(origin, destination, legs)
        }
    }
}

internal class NoOutdoorRoute : IllegalStateException("离线路网未找到连通的校外骑行路线")
