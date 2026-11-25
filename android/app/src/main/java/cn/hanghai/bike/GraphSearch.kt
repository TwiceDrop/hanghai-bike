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
    }

    private val pages = arrayOfNulls<Page>((nodeCount + 511) ushr 9)

    operator fun get(node: Int): Page {
        val i = node ushr 9
        return pages[i] ?: Page().also { pages[i] = it }
    }

    fun cost(node: Int) = get(node).costs[node and 511]

    fun previous(node: Int) = get(node).previous[node and 511]

    fun set(node: Int, cost: Double, parent: Int) {
        val page = get(node)
        page.costs[node and 511] = cost
        page.previous[node and 511] = parent
    }
}
