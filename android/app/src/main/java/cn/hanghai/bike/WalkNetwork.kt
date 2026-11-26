package cn.hanghai.bike

import java.nio.ByteBuffer

class WalkNetwork(data: ByteBuffer) {
    private val graph = IndexedGraph(data, 0x48574b31)
    private val searchPool = WorkspacePool(graph.nodeCount)

    internal fun anchor(p: GeoPoint) = graph.nearest(p, 120.0, 1).firstOrNull()?.node ?: -1

    internal fun newSearch() = SearchWorkspace(graph.nodeCount)

    internal fun <T> withSearch(
        reuse: SearchWorkspace? = null,
        block: (SearchWorkspace) -> T,
    ): T = searchPool.withWorkspace(reuse, block)

    @JvmOverloads
    fun path(from: GeoPoint, to: GeoPoint, maxMetres: Double = 5000.0): RidePath? {
        if (from == to) return RidePath(listOf(from), 0.0)
        if (from.distanceTo(to) > maxMetres) return null
        return path(from, to, maxMetres, anchor(from), anchor(to))
    }

    @JvmOverloads
    internal fun path(
        from: GeoPoint,
        to: GeoPoint,
        maxMetres: Double,
        start: Int,
        end: Int,
        reuse: SearchWorkspace? = null,
    ): RidePath? {
        if (from == to) return RidePath(listOf(from), 0.0)
        if (start < 0 || end < 0 || from.distanceTo(to) > maxMetres) return null
        val endPoint = graph.point(end)
        return withSearch(reuse) { search ->
            search.reset()
            val pages = search.pages
            val queue = search.queue
            pages.set(start, 0.0, -1)
            queue.add(start, 0.0, graph.distance(start, endPoint))
            while (queue.size > 0) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val node = queue.node
                val distance = queue.cost
                queue.remove()
                if (distance != pages.cost(node)) continue
                if (node == end) {
                    val path = mutableListOf(to, endPoint)
                    var id = end
                    while (id != start) {
                        id = pages.previous(id)
                        path.add(graph.point(id))
                    }
                    path.add(from)
                    path.reverse()
                    return@withSearch RidePath(
                        path,
                        from.distanceTo(graph.point(start)) + distance + endPoint.distanceTo(to),
                    )
                }
                for (i in graph.edgeStart(node) until graph.edgeStart(node + 1)) {
                    val next = graph.edge(i)
                    val cost = distance + graph.distance(node, next)
                    val score = cost + graph.distance(next, endPoint)
                    // Only search local access walks. Large detours are unsuitable station connections.
                    if (score <= maxMetres && cost < pages.cost(next)) {
                        pages.set(next, cost, node)
                        queue.add(next, cost, score)
                    }
                }
            }
            null
        }
    }

    companion object {
        fun load(context: android.content.Context): WalkNetwork =
            WalkNetwork(IndexedGraph.map(context, "streets.walkmap"))
    }
}
