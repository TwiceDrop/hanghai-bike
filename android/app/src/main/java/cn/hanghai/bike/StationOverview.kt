package cn.hanghai.bike

import androidx.compose.runtime.Stable
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

private val DISPLACEMENT_DIRECTIONS =
    arrayOf(
        1.0 to 0.0,
        -1.0 to 0.0,
        0.0 to 1.0,
        0.0 to -1.0,
        0.70710678 to 0.70710678,
        0.70710678 to -0.70710678,
        -0.70710678 to 0.70710678,
        -0.70710678 to -0.70710678,
    )

/**
 * Pure-city quadtrees. Groups and their label positions are defined for the whole map at each
 * scale.
 */
@Stable
internal class StationOverview(stations: List<Station>) {
    val active = stations.filterNot(Station::inactive)
    val bounds = if (active.isEmpty()) regionalBounds else GeoBounds.enclosing(active.map(Station::point))
    val hangzhou = active.count { it.city == "杭州" }
    private val roots =
        active.groupBy(Station::city).map { (_, group) ->
            Tile(GeoBounds.enclosing(group.map(Station::point)), group)
        }

    class Tile(val bounds: GeoBounds, stations: List<Station>) {
        val count = stations.size
        val city = stations.first().city
        val centre =
            GeoPoint(
                stations.sumOf { it.point.lon } / count,
                stations.sumOf { it.point.lat } / count,
            )
        private val span =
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

        fun collect(maxSpan: Double, result: MutableList<Tile>) {
            if (children.isEmpty() || span <= maxSpan) result.add(this)
            else children.forEach { it.collect(maxSpan, result) }
        }

        private fun distanceToBounds(point: GeoPoint): Double {
            val dx =
                when {
                    point.lon < bounds.west -> (bounds.west - point.lon) * METRES_PER_LON
                    point.lon > bounds.east -> (point.lon - bounds.east) * METRES_PER_LON
                    else -> 0.0
                }
            val dy =
                when {
                    point.lat < bounds.south -> (bounds.south - point.lat) * METRES_PER_LAT
                    point.lat > bounds.north -> (point.lat - bounds.north) * METRES_PER_LAT
                    else -> 0.0
                }
            return sqrt(dx * dx + dy * dy)
        }

        fun nearestDistance(point: GeoPoint, cutoffMetres: Double): Double {
            var best = cutoffMetres
            if (distanceToBounds(point) >= best) return best
            if (children.isEmpty()) {
                for (station in members) {
                    val d = station.point.distanceTo(point)
                    if (d < best) best = d
                }
                return best
            }
            val ordered = if (children.size <= 1) children else children.sortedBy { it.distanceToBounds(point) }
            for (child in ordered) {
                if (child.distanceToBounds(point) >= best) break
                val d = child.nearestDistance(point, best)
                if (d < best) best = d
            }
            return best
        }
    }

    class Marker(first: Tile) {
        val centre = first.centre
        val city = first.city
        private val tiles = mutableListOf(first)
        var count = first.count
            private set

        val single
            get() = if (count == 1) tiles.first().members.single() else null

        val terminal
            get() = tiles.size == 1 && tiles.first().children.isEmpty()

        val radiusDp
            get() =
                when {
                    count == 1 -> 4
                    count < 100 -> 9
                    count < 1000 -> 12
                    else -> 15
                }

        fun add(tile: Tile) {
            require(tile.city == city)
            tiles.add(tile)
            count += tile.count
        }

        fun stations(): List<Station> = buildList {
            fun visit(tile: Tile) {
                addAll(tile.members)
                tile.children.forEach(::visit)
            }
            tiles.forEach(::visit)
        }
    }

    data class Label(val marker: Marker, val position: GeoPoint)

    class Level(labels: List<Label>) {
        private val sorted = labels.sortedBy { it.position.lon }

        fun visible(view: GeoBounds, displaced: MutableList<Label>? = null): List<Label> {
            var low = 0
            var high = sorted.size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (sorted[mid].position.lon < view.west) low = mid + 1 else high = mid
            }
            return buildList {
                var i = low
                while (i < sorted.size) {
                    val label = sorted[i++]
                    if (label.position.lon > view.east) break
                    if (label.position.lat in view.south..view.north) {
                        add(label)
                        if (displaced != null && label.position != label.marker.centre)
                            displaced.add(label)
                    }
                }
            }
        }
    }

    /** Reuses visible markers across small pan steps within a 2x2 overscan window. */
    class MarkerWindow {
        private var level: Level? = null
        private var covered: GeoBounds? = null
        private var padLon = 0.0
        private var padLat = 0.0
        private var cachedAll: List<Label> = emptyList()
        private var cachedDisplaced: List<Label> = emptyList()

        fun query(
            level: Level?,
            view: GeoBounds,
            padMetres: Double,
        ): Pair<List<Label>, List<Label>> {
            if (level == null) {
                if (this.level != null) {
                    this.level = null
                    covered = null
                    cachedAll = emptyList()
                    cachedDisplaced = emptyList()
                }
                return cachedAll to cachedDisplaced
            }
            val pLon = padMetres / METRES_PER_LON
            val pLat = padMetres / METRES_PER_LAT
            val tight =
                GeoBounds(view.west - pLon, view.south - pLat, view.east + pLon, view.north + pLat)
            val window = covered
            if (
                this.level === level &&
                    window != null &&
                    window.west <= tight.west &&
                    window.east >= tight.east &&
                    window.south <= tight.south &&
                    window.north >= tight.north &&
                    pLon <= padLon * 1.15 &&
                    pLat <= padLat * 1.15
            ) {
                return cachedAll to cachedDisplaced
            }
            val spanLon = (view.east - view.west).coerceAtLeast(0.0)
            val spanLat = (view.north - view.south).coerceAtLeast(0.0)
            val queryBounds =
                GeoBounds(
                    tight.west - spanLon * 0.5,
                    tight.south - spanLat * 0.5,
                    tight.east + spanLon * 0.5,
                    tight.north + spanLat * 0.5,
                )
            val displaced = ArrayList<Label>()
            val all = level.visible(queryBounds, displaced)
            this.level = level
            this.covered = queryBounds
            this.padLon = pLon
            this.padLat = pLat
            this.cachedAll = all
            this.cachedDisplaced = displaced
            return all to displaced
        }
    }

    private class Grid<T>(private val step: Double) {
        private val cells = HashMap<Long, MutableList<T>>()

        private fun x(point: GeoPoint) = floor(point.lon * METRES_PER_LON / step).toInt()

        private fun y(point: GeoPoint) = floor(point.lat * METRES_PER_LAT / step).toInt()

        private fun key(x: Int, y: Int) = (x.toLong() shl 32) xor (y.toLong() and 0xffffffffL)

        fun add(point: GeoPoint, value: T) {
            cells.getOrPut(key(x(point), y(point))) { mutableListOf() }.add(value)
        }

        fun near(point: GeoPoint, matches: (T) -> Boolean): T? {
            val x = x(point)
            val y = y(point)
            for (i in x - 1..x + 1) for (j in y - 1..y + 1) {
                cells[key(i, j)]?.firstOrNull(matches)?.let {
                    return it
                }
            }
            return null
        }
    }

    fun nearestDistance(point: GeoPoint, maxMetres: Double = Double.POSITIVE_INFINITY): Double? {
        val initialCutoff = if (maxMetres.isFinite()) Math.nextUp(maxMetres) else Double.POSITIVE_INFINITY
        var best = initialCutoff
        for (root in roots) {
            best = root.nearestDistance(point, best)
        }
        return if (best <= maxMetres && best < Double.POSITIVE_INFINITY) best else null
    }

    // A scale band spans half a power of two. Cache built layers, not camera positions.
    private val levels = mutableMapOf<Int, Level>()
    val initialLevel by lazy { level(band(1024.0)) }

    @Synchronized
    fun level(band: Int): Level =
        levels.getOrPut(band) {
            val scale = 2.0.pow(band / 2.0)
            val step = 32 * scale
            val groups = mutableListOf<Marker>()
            for (root in roots) {
                val index = Grid<Marker>(step)
                val tiles = buildList {
                    root.collect(if (scale >= 1024) Double.MAX_VALUE else 36 * scale, this)
                }
                for (tile in tiles.sortedByDescending { it.count }) {
                    val existing =
                        index.near(tile.centre) { it.centre.distanceTo(tile.centre) < step }
                    if (existing != null) existing.add(tile)
                    else {
                        val group = Marker(tile)
                        index.add(group.centre, group)
                        groups.add(group)
                    }
                }
            }
            // At city boundaries two independently counted labels can share the same map location.
            // Give the obscured label the nearest available slot and keep its true tap/zoom anchor.
            val placed = Grid<Label>(step)
            Level(
                groups
                    .sortedByDescending { it.count }
                    .map { group ->
                        val anchor = group.centre
                        fun free(p: GeoPoint) =
                            placed.near(p) {
                                it.position.distanceTo(p) <
                                    (it.marker.radiusDp + group.radiusDp + 2) * scale
                            } == null
                        var position = anchor
                        if (!free(anchor)) {
                            val side = if (group.city == "杭州") -1 else 1
                            var offset = 4 * scale
                            search@ while (true) {
                                for ((dirX, dirY) in DISPLACEMENT_DIRECTIONS) {
                                    val candidate =
                                        GeoPoint(
                                            anchor.lon + side * dirX * offset / METRES_PER_LON,
                                            anchor.lat + dirY * offset / METRES_PER_LAT,
                                        )
                                    if (free(candidate)) {
                                        position = candidate
                                        break@search
                                    }
                                }
                                offset += 4 * scale
                            }
                        }
                        Label(group, position).also { placed.add(position, it) }
                    }
            )
        }

    companion object {
        fun band(metresPerDp: Double) = ceil(2 * log2(metresPerDp.coerceIn(0.125, 16384.0))).toInt()
    }
}
