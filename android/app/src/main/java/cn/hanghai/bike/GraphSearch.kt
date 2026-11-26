package cn.hanghai.bike

/** A* frontier. A heap entry keeps its own cost so stale entries can be skipped. */
internal class SearchQueue {
    private var nodes = IntArray(64)
    private var costs = DoubleArray(nodes.size)
    private var scores = DoubleArray(nodes.size)
    var size = 0
        private set

    val node
        get() = nodes[0]

    val cost
        get() = costs[0]

    val score
        get() = scores[0]

    fun clear() {
        size = 0
    }

    fun add(node: Int, cost: Double, score: Double) {
        if (size == nodes.size) {
            nodes = nodes.copyOf(size * 2)
            costs = costs.copyOf(size * 2)
            scores = scores.copyOf(size * 2)
        }
        var slot = size++
        while (slot > 0) {
            val parent = (slot - 1) ushr 1
            if (score >= scores[parent]) break
            copy(parent, slot)
            slot = parent
        }
        set(slot, node, cost, score)
    }

    fun remove() {
        val last = --size
        if (last == 0) return
        val node = nodes[last]
        val cost = costs[last]
        val score = scores[last]
        var slot = 0
        while (slot < size / 2) {
            var child = slot * 2 + 1
            if (child + 1 < size && scores[child + 1] < scores[child]) child++
            if (score <= scores[child]) break
            copy(child, slot)
            slot = child
        }
        set(slot, node, cost, score)
    }

    private fun copy(from: Int, to: Int) = set(to, nodes[from], costs[from], scores[from])

    private fun set(slot: Int, node: Int, cost: Double, score: Double) {
        nodes[slot] = node
        costs[slot] = cost
        scores[slot] = score
    }
}

internal class SearchPages(nodeCount: Int) {
    class Page {
        val costs = DoubleArray(512) { Double.POSITIVE_INFINITY }
        val previous = IntArray(512) { -1 }
        val stamps = IntArray(512)
    }

    private val pages = arrayOfNulls<Page>((nodeCount + 511) ushr 9)
    private var generation = 1

    fun reset() {
        if (generation == Int.MAX_VALUE) {
            pages.forEach { it?.stamps?.fill(0) }
            generation = 1
        } else generation++
    }

    operator fun get(node: Int): Page {
        val i = node ushr 9
        return pages[i] ?: Page().also { pages[i] = it }
    }

    fun cost(node: Int): Double {
        val page = pages[node ushr 9] ?: return Double.POSITIVE_INFINITY
        val slot = node and 511
        return if (page.stamps[slot] == generation) page.costs[slot] else Double.POSITIVE_INFINITY
    }

    fun previous(node: Int): Int {
        val page = pages[node ushr 9] ?: return -1
        val slot = node and 511
        return if (page.stamps[slot] == generation) page.previous[slot] else -1
    }

    fun set(node: Int, cost: Double, parent: Int) {
        val page = get(node)
        val slot = node and 511
        page.stamps[slot] = generation
        page.costs[slot] = cost
        page.previous[slot] = parent
    }
}

/** Owned by one call stack. Start a fresh search before seeding the frontier. */
internal class SearchWorkspace(nodeCount: Int) {
    val pages = SearchPages(nodeCount)
    val queue = SearchQueue()

    fun reset() {
        pages.reset()
        queue.clear()
    }
}

/** Retains a small pool of search page tables across concurrent route searches. */
internal class WorkspacePool(private val nodeCount: Int, private val maxRetained: Int = 6) {
    private val idle = ArrayDeque<SearchWorkspace>(maxRetained)

    inline fun <T> withWorkspace(reuse: SearchWorkspace? = null, block: (SearchWorkspace) -> T): T {
        val search = reuse ?: acquire()
        try {
            return block(search)
        } finally {
            if (reuse == null) release(search)
        }
    }

    fun acquire(): SearchWorkspace =
        synchronized(idle) { idle.removeLastOrNull() } ?: SearchWorkspace(nodeCount)

    fun release(workspace: SearchWorkspace) {
        workspace.queue.clear()
        synchronized(idle) {
            if (idle.size < maxRetained) idle.addLast(workspace)
        }
    }
}
