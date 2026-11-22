package cn.hanghai.bike

import java.nio.ByteBuffer
import java.util.PriorityQueue

class WalkNetwork(data: ByteBuffer) {
    private val graph = IndexedGraph(data, 0x48574b31)

    private data class Visit(val node: Int, val distance: Double, val score: Double)

    @JvmOverloads
    fun path(from: GeoPoint, to: GeoPoint, maxMetres: Double = 5000.0): RidePath? {
        if (from == to) return RidePath(listOf(from), 0.0)
        if (from.distanceTo(to) > maxMetres) return null
        val start = graph.nearest(from, 120.0, 1).firstOrNull()?.node ?: return null
        val end = graph.nearest(to, 120.0, 1).firstOrNull()?.node ?: return null
        val endPoint = graph.point(end)
        val costs = hashMapOf(start to 0.0)
        val previous = HashMap<Int, Int>()
        val queue = PriorityQueue(compareBy(Visit::score))
        queue.add(Visit(start, 0.0, graph.point(start).distanceTo(endPoint)))
        while (queue.isNotEmpty()) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val visit = queue.remove()
            if (visit.distance != costs[visit.node]) continue
            if (visit.node == end) {
                val path = mutableListOf(to, endPoint)
                var id = end
                while (id != start) {
                    id = previous.getValue(id)
                    path.add(graph.point(id))
                }
                path.add(from)
                path.reverse()
                return RidePath(
                    path,
                    from.distanceTo(graph.point(start)) + visit.distance + endPoint.distanceTo(to),
                )
            }
            val p = graph.point(visit.node)
            for (i in graph.edgeStart(visit.node) until graph.edgeStart(visit.node + 1)) {
                val next = graph.edge(i)
                val q = graph.point(next)
                val cost = visit.distance + p.distanceTo(q)
                val score = cost + q.distanceTo(endPoint)
                // Only search local access walks. Large detours are unsuitable station connections.
                if (score <= maxMetres && cost < (costs[next] ?: Double.POSITIVE_INFINITY)) {
                    costs[next] = cost
                    previous[next] = visit.node
                    queue.add(Visit(next, cost, score))
                }
            }
        }
        return null
    }

    companion object {
        fun load(context: android.content.Context): WalkNetwork =
            WalkNetwork(IndexedGraph.map(context, "streets.walkmap"))
    }
}
