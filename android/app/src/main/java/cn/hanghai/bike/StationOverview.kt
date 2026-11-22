package cn.hanghai.bike

import kotlin.math.max

/**
 * A sparse quadtree, built once with the catalog. Each active station belongs to exactly one leaf.
 */
internal class StationOverview(stations: List<Station>) {
    val active = stations.filterNot(Station::inactive)
    val bounds = GeoBounds.enclosing(active.map(Station::point))
    val hangzhou = active.count { it.city == "杭州" }
    private val root = Tile(bounds, active)

    class Tile(val bounds: GeoBounds, stations: List<Station>) {
        val count = stations.size
        val centre =
            GeoPoint(
                stations.sumOf { it.point.lon } / count,
                stations.sumOf { it.point.lat } / count,
            )
        val hangzhouCount = stations.count { it.city == "杭州" }
        val span =
            max(
                (bounds.east - bounds.west) * METRES_PER_LON,
                (bounds.north - bounds.south) * METRES_PER_LAT,
            )
        val members: List<Station>
        val children: List<Tile>

        init {
            if (count == 1 || span <= 4) {
                members = stations
                children = emptyList()
            } else {
                members = emptyList()
                val midX = (bounds.west + bounds.east) / 2
                val midY = (bounds.south + bounds.north) / 2
                children =
                    stations
                        .groupBy {
                            (if (it.point.lon >= midX) 1 else 0) +
                                (if (it.point.lat >= midY) 2 else 0)
                        }
                        .map { (quadrant, group) ->
                            val east = quadrant and 1 != 0
                            val north = quadrant and 2 != 0
                            Tile(
                                GeoBounds(
                                    if (east) midX else bounds.west,
                                    if (north) midY else bounds.south,
                                    if (east) bounds.east else midX,
                                    if (north) bounds.north else midY,
                                ),
                                group,
                            )
                        }
            }
        }

        fun collect(view: GeoBounds, maxSpan: Double, result: MutableList<Tile>) {
            if (
                bounds.east < view.west ||
                    bounds.west > view.east ||
                    bounds.north < view.south ||
                    bounds.south > view.north
            )
                return
            if (children.isEmpty() || (span <= maxSpan && view.contains(centre))) {
                if (view.contains(centre)) result.add(this)
            } else {
                for (child in children) child.collect(view, maxSpan, result)
            }
        }
    }

    class Marker(first: Tile) {
        val centre = first.centre
        private val tiles = mutableListOf(first)
        var count = first.count
            private set

        private var hangzhouCount = first.hangzhouCount
        val city
            get() = if (hangzhouCount * 2 >= count) "杭州" else "海宁"

        val single
            get() = if (count == 1) tiles.first().members.single() else null

        val terminal
            get() = tiles.size == 1 && tiles.first().children.isEmpty()

        fun add(tile: Tile) {
            tiles.add(tile)
            count += tile.count
            hangzhouCount += tile.hangzhouCount
        }

        fun stations(): List<Station> = buildList {
            fun visit(tile: Tile) {
                addAll(tile.members)
                tile.children.forEach(::visit)
            }
            tiles.forEach(::visit)
        }
    }

    fun markers(view: GeoBounds, metresPerDp: Double): List<Marker> {
        val groups = mutableListOf<Marker>()
        // Anchor to the densest tile. Adjacent tiles' centroids can otherwise lie on top of each
        // other.
        val separation = 32 * metresPerDp
        val distanceSquared = separation * separation
        for (tile in visible(view, 56 * metresPerDp).sortedByDescending { it.count }) {
            val previous =
                groups.firstOrNull {
                    val x = (it.centre.lon - tile.centre.lon) * METRES_PER_LON
                    val y = (it.centre.lat - tile.centre.lat) * METRES_PER_LAT
                    x * x + y * y < distanceSquared
                }
            if (previous == null) groups.add(Marker(tile)) else previous.add(tile)
        }
        return groups
    }

    fun visible(view: GeoBounds, maxSpan: Double): List<Tile> = buildList {
        root.collect(view, maxSpan, this)
    }
}
