package cn.hanghai.bike

import android.content.Context
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.roundToInt

/** A directed OSM motorcar graph. Search buffers are local to one set of alternatives. */
internal class DrivingNetwork
private constructor(
    private val graph: IndexedGraph,
    private val edgeCount: Int,
    private val turns: Map<Int, Map<Int, Set<Int>>>,
) {
    private data class Route(val nodes: List<Int>, val metres: Double, val seconds: Double)

    private fun junction(node: Int) =
        if (node < graph.nodeCount) node else graph.edge(node - graph.nodeCount) ushr 3

    // Fast through roads are usable for driving but make poor rental transfer points.
    fun meetingPoints(point: GeoPoint): List<GeoPoint> =
        graph
            .nearest(point, 240.0, 20)
            .asSequence()
            .filter { candidate ->
                (graph.edgeStart(candidate.node) until graph.edgeStart(candidate.node + 1)).any {
                    (graph.edge(it) and 7) <= 3
                }
            }
            .take(5)
            .map { graph.point(it.node) }
            .toList()

    fun routes(origin: GeoPoint, destination: GeoPoint): List<DriveEstimate> {
        fun nearby(point: GeoPoint) =
            graph.nearest(point, 240.0, 8).let { candidates ->
                val closest = candidates.firstOrNull()?.gap ?: return@let emptyList()
                candidates.takeWhile { it.gap <= closest + 85 }
            }
        val starts = nearby(origin)
        val finishes = nearby(destination)
        if (starts.isEmpty() || finishes.isEmpty()) return emptyList()
        val search = SearchWorkspace(graph.nodeCount + edgeCount)
        val main = search(starts, finishes, destination, search) ?: return emptyList()
        val start = listOf(IndexedGraph.Candidate(main.nodes.first(), 0.0))
        val finish = listOf(IndexedGraph.Candidate(main.nodes.last(), 0.0))
        val target = graph.point(main.nodes.last())
        val result = mutableListOf(main to "最快")
        fun distinct(route: Route) =
            result.all { (existing, _) ->
                val other = existing.nodes.zipWithNext(::undirected).toHashSet()
                val overlap =
                    route.nodes.zipWithNext().sumOf { (a, b) ->
                        if (undirected(a, b) in other) graph.distance(a, b) else 0.0
                    }
                overlap < minOf(existing.metres, route.metres) * .88
            }

        // Limit extra search work, but exhaust the frontier for the initial connectivity check.
        search(start, finish, target, search, shortest = true, limit = 280_000)
            ?.takeIf(::distinct)
            ?.let { result += it to "里程较短" }
        for (penalty in listOf(.65, 1.5, 3.0)) {
            if (result.size == 3) break
            val used = result.flatMap { it.first.nodes.zipWithNext(::undirected) }.toHashSet()
            val alternative =
                search(
                    start,
                    finish,
                    target,
                    search,
                    used = used,
                    penalty = penalty,
                    limit = 280_000,
                ) ?: continue
            if (
                alternative.metres <= main.metres * 1.65 &&
                    alternative.seconds <= main.seconds * 1.8 &&
                    distinct(alternative)
            ) {
                result += alternative to "备选道路 ${result.size + 1}"
            }
        }
        return result.map { (route, name) ->
            DriveEstimate(
                route.metres.roundToInt().coerceAtLeast(1),
                ceil(route.seconds).toInt().coerceAtLeast(1),
                null,
                route.nodes.map(graph::point),
                name,
                offline = true,
            )
        }
    }

    private fun search(
        starts: List<IndexedGraph.Candidate>,
        finishes: List<IndexedGraph.Candidate>,
        target: GeoPoint,
        workspace: SearchWorkspace,
        shortest: Boolean = false,
        used: Set<Long> = emptySet(),
        penalty: Double = 0.0,
        limit: Int = Int.MAX_VALUE,
    ): Route? {
        workspace.reset()
        val pages = workspace.pages
        val queue = workspace.queue
        val scale = if (shortest) 1.0 else SECONDS_PER_METRE.last()
        val snapCost = if (shortest) 4.0 else 1.0
        for ((node, gap) in starts) {
            val cost = gap * snapCost
            pages.set(node, cost, -1)
            queue.add(node, cost, cost + graph.distance(node, target) * scale)
        }
        val finishNodes = finishes.map { it.node }.toIntArray()
        val finishGaps = finishes.map { it.gap }.toDoubleArray()
        // Visits are keyed by incoming edge only at junctions with a restriction. At every
        // other vertex the best cost dominates regardless of how the vehicle got there.
        var best = Double.POSITIVE_INFINITY
        var end = -1
        var visited = 0
        // The heuristic targets the original drop-off. The snap cost is at least its scale,
        // so it is still a lower bound for every possible finishing vertex.
        while (queue.size > 0) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            if (queue.score >= best) break
            val state = queue.node
            val cost = queue.cost
            queue.remove()
            if (pages.cost(state) != cost) continue
            if (++visited > limit) return null
            val node = junction(state)
            val parent = pages.previous(state)
            val finish = finishNodes.indexOf(node)
            if (finish >= 0 && parent >= 0 && cost + finishGaps[finish] * snapCost < best) {
                best = cost + finishGaps[finish] * snapCost
                end = state
            }
            val forbidden = if (parent >= 0) turns[node]?.get(junction(parent)) else null
            for (arc in graph.edgeStart(node) until graph.edgeStart(node + 1)) {
                val packed = graph.edge(arc)
                val next = packed ushr 3
                if (forbidden?.contains(next) == true) continue
                val nextState = if (next in turns) graph.nodeCount + arc else next
                val distance = graph.distance(node, next)
                val factor = if (shortest) 1.0 else SECONDS_PER_METRE[packed and 7]
                val extra =
                    if (used.isNotEmpty() && undirected(node, next) in used) penalty else 0.0
                val weight = cost + distance * factor * (1 + extra)
                if (weight >= pages.cost(nextState)) continue
                pages.set(nextState, weight, state)
                queue.add(nextState, weight, weight + graph.distance(next, target) * scale)
            }
        }
        if (end == -1) return null
        val path = ArrayList<Int>()
        var metres = 0.0
        var seconds = 0.0
        var state = end
        while (state != -1) {
            val node = junction(state)
            path += node
            val parent = pages.previous(state)
            if (parent != -1) {
                val from = junction(parent)
                val distance = graph.distance(from, node)
                val speed =
                    if (state >= graph.nodeCount) graph.edge(state - graph.nodeCount) and 7
                    else
                        (graph.edgeStart(from) until graph.edgeStart(from + 1))
                            .asSequence()
                            .map(graph::edge)
                            .filter { it ushr 3 == node }
                            .maxOf { it and 7 }
                metres += distance
                seconds += distance * SECONDS_PER_METRE[speed]
            }
            state = parent
        }
        if (metres < 1) return null
        path.reverse()
        return Route(path, metres, seconds)
    }

    companion object {
        private const val ASSET = "streets.drivegraph"
        private const val MAGIC = 0x48444331
        private val SECONDS_PER_METRE =
            doubleArrayOf(15.0, 25.0, 35.0, 45.0, 60.0, 80.0, 100.0)
                .map { 3.6 / it }
                .toDoubleArray()

        private fun undirected(a: Int, b: Int) =
            (minOf(a, b).toLong() shl 32) or maxOf(a, b).toLong()

        fun load(context: Context) = read(IndexedGraph.map(context, ASSET))

        internal fun read(data: ByteBuffer): DrivingNetwork {
            val tiles = data.getInt(4)
            val nodes = data.getInt(8)
            val edges = data.getInt(12)
            val end = 16L + tiles * 12L + (nodes + 1L) * 12 + edges * 4L
            require(tiles > 0 && nodes > 0 && edges > 0 && end <= data.limit())
            val graph = IndexedGraph(data.duplicate().apply { limit(end.toInt()) }, MAGIC)
            val rules = HashMap<Int, MutableMap<Int, MutableSet<Int>>>()
            require((data.limit() - end) % 12 == 0L)
            for (index in end.toInt() until data.limit() step 12) {
                val via = data.getInt(index)
                val from = data.getInt(index + 4)
                val to = data.getInt(index + 8)
                require(via in 0 until nodes && from in 0 until nodes && to in 0 until nodes)
                rules.getOrPut(via) { HashMap() }.getOrPut(from) { HashSet() }.add(to)
            }
            return DrivingNetwork(graph, edges, rules)
        }
    }
}
