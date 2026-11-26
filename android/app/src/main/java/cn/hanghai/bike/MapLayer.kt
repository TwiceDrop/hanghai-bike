package cn.hanghai.bike

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow

internal const val STREET_TILE_PX = 512

internal fun streetZoomBand(widthMetres: Double): Int =
    floor(ln(widthMetres.coerceAtLeast(1.0)) / ln(2.0)).toInt()

internal fun streetTileWorldMetres(zoomBand: Int): Double = 2.0.pow(zoomBand) * 0.5

internal fun streetDetailForBand(zoomBand: Int): Int =
    when {
        zoomBand >= 12 -> 2
        zoomBand >= 10 -> 3
        else -> 4
    }

internal fun streetDetailForWidth(widthMetres: Double): Int =
    streetDetailForBand(streetZoomBand(widthMetres))

internal data class StreetTileKey(
    val tx: Int,
    val ty: Int,
    val zoomBand: Int,
    val detail: Int,
    val dark: Boolean,
) {
    fun bounds(): GeoBounds {
        val span = streetTileWorldMetres(zoomBand)
        val dLon = span / METRES_PER_LON
        val dLat = span / METRES_PER_LAT
        return GeoBounds(tx * dLon, ty * dLat, (tx + 1) * dLon, (ty + 1) * dLat)
    }

    fun queryBounds(): GeoBounds {
        val b = bounds()
        val padLon = (b.east - b.west) * 0.04
        val padLat = (b.north - b.south) * 0.04
        return GeoBounds(b.west - padLon, b.south - padLat, b.east + padLon, b.north + padLat)
    }

    fun centre(): GeoPoint {
        val b = bounds()
        return GeoPoint((b.west + b.east) / 2, (b.south + b.north) / 2)
    }
}

internal fun visibleTileKeys(
    view: GeoBounds,
    widthMetres: Double,
    detail: Int? = null,
    dark: Boolean,
): List<StreetTileKey> {
    if (widthMetres >= 18_000) return emptyList()
    // Pick a grid that fits even when panning straddles an extra row or column.
    var band = streetZoomBand(widthMetres)
    val width = (view.east - view.west) * METRES_PER_LON
    val height = (view.north - view.south) * METRES_PER_LAT
    if (!width.isFinite() || !height.isFinite() || width < 0 || height < 0) return emptyList()
    while (true) {
        val span = streetTileWorldMetres(band)
        if ((ceil(width / span) + 1) * (ceil(height / span) + 1) <= 24) break
        band++
    }
    val resolvedDetail = detail ?: streetDetailForBand(band)
    val span = streetTileWorldMetres(band)
    val dLon = span / METRES_PER_LON
    val dLat = span / METRES_PER_LAT
    val minX = floor(view.west / dLon).toInt()
    val maxX = floor(view.east / dLon).toInt()
    val minY = floor(view.south / dLat).toInt()
    val maxY = floor(view.north / dLat).toInt()
    val cols = (maxX - minX + 1).coerceAtLeast(0)
    val rows = (maxY - minY + 1).coerceAtLeast(0)
    if (cols == 0 || rows == 0) return emptyList()
    return buildList(cols * rows) {
        for (ty in minY..maxY) for (tx in minX..maxX) add(StreetTileKey(tx, ty, band, resolvedDetail, dark))
    }
}

internal data class LayerKey(val centre: GeoPoint, val bounds: GeoBounds) {
    companion object {
        fun forStreetView(centre: GeoPoint, width: Double, ratio: Double): LayerKey? {
            if (width >= 18_000 || ratio <= 0.0 || !ratio.isFinite()) return null
            val bucket = 2.0.pow(floor(ln(width) / ln(2.0)))
            val step = bucket / 2
            val bucketRatio = ceil((ratio * 4.0).coerceAtLeast(1.0)) / 4.0
            val x = step / METRES_PER_LON
            val y = step / METRES_PER_LAT
            val p = GeoPoint((floor(centre.lon / x) + 0.5) * x, (floor(centre.lat / y) + 0.5) * y)
            val w = (bucket + step) / METRES_PER_LON
            val h = (bucket * bucketRatio + step) / METRES_PER_LAT
            return LayerKey(p, GeoBounds(p.lon - w, p.lat - h, p.lon + w, p.lat + h))
        }
    }
}

internal fun expandCachedTileKeys(
    wanted: List<StreetTileKey>,
    contains: (StreetTileKey) -> Boolean,
): List<StreetTileKey> {
    if (wanted.isEmpty()) return emptyList()
    val first = wanted.first()
    val last = wanted.last()
    var minX = first.tx
    var maxX = last.tx
    var minY = first.ty
    var maxY = last.ty
    for (key in wanted) {
        if (!contains(key)) return emptyList()
    }
    fun tryWest(): Boolean {
        val col = minX - 1
        for (ty in minY..maxY) if (!contains(first.copy(tx = col, ty = ty))) return false
        minX = col
        return true
    }
    fun tryEast(): Boolean {
        val col = maxX + 1
        for (ty in minY..maxY) if (!contains(first.copy(tx = col, ty = ty))) return false
        maxX = col
        return true
    }
    fun trySouth(): Boolean {
        val row = minY - 1
        for (tx in minX..maxX) if (!contains(first.copy(tx = tx, ty = row))) return false
        minY = row
        return true
    }
    fun tryNorth(): Boolean {
        val row = maxY + 1
        for (tx in minX..maxX) if (!contains(first.copy(tx = tx, ty = row))) return false
        maxY = row
        return true
    }
    tryWest()
    tryEast()
    trySouth()
    tryNorth()
    return buildList((maxX - minX + 1) * (maxY - minY + 1)) {
        for (ty in minY..maxY) for (tx in minX..maxX) {
            add(first.copy(tx = tx, ty = ty))
        }
    }
}

internal fun expandCachedTiles(
    wanted: List<StreetTileKey>,
    get: (StreetTileKey) -> StreetTile?,
): List<StreetTile>? {
    if (wanted.isEmpty()) return emptyList()
    val keys = expandCachedTileKeys(wanted) { get(it) != null }
    if (keys.isEmpty()) return null
    return keys.map { checkNotNull(get(it)) }
}

internal fun ringPrefetchKeys(wanted: List<StreetTileKey>, maxTotal: Int = 30): List<StreetTileKey> {
    if (wanted.isEmpty()) return emptyList()
    val first = wanted.first()
    val last = wanted.last()
    val cols = last.tx - first.tx + 1
    val rows = last.ty - first.ty + 1
    if ((cols + 2) * (rows + 2) > maxTotal) return emptyList()
    return buildList((cols + 2) * (rows + 2) - wanted.size) {
        val minX = first.tx - 1
        val maxX = last.tx + 1
        val minY = first.ty - 1
        val maxY = last.ty + 1
        for (tx in minX..maxX) add(first.copy(tx = tx, ty = minY))
        for (ty in first.ty..last.ty) {
            add(first.copy(tx = minX, ty = ty))
            add(first.copy(tx = maxX, ty = ty))
        }
        for (tx in minX..maxX) add(first.copy(tx = tx, ty = maxY))
    }
}

internal class MapLayer private constructor() {
    companion object {
        private val pathPool = ArrayDeque<Array<Path>>(8)

        private fun acquirePaths(): Array<Path> =
            synchronized(pathPool) { pathPool.removeLastOrNull() } ?: Array(13) { Path() }

        fun recycleTileVectors(paths: Array<Path>) {
            for (path in paths) path.reset()
            synchronized(pathPool) {
                if (pathPool.size < 8) pathPool.addLast(paths)
            }
        }

        private fun readVarUInt(blob: ByteArray, start: Int): Long {
            var pos = start
            var result = 0
            var shift = 0
            while (true) {
                val byte = blob[pos++].toInt() and 255
                result = result or ((byte and 127) shl shift)
                if (byte < 128) return (pos.toLong() shl 32) or (result.toLong() and 0xffffffffL)
                shift += 7
            }
        }

        private fun decodePaths(
            store: CityMap,
            bounds: GeoBounds,
            centre: GeoPoint,
            detail: Int,
        ): Array<Path> {
            val paths = acquirePaths()
            val centreLon = centre.lon
            val centreLat = centre.lat
            try {
                store.geometry(bounds, detail) { kind, blob ->
                    val target = paths[kind]
                    var pos = 0
                    val size = blob.size
                    while (pos < size) {
                        val packedCount = readVarUInt(blob, pos)
                        val count = packedCount.toInt()
                        pos = (packedCount ushr 32).toInt()
                        var lon = 0
                        var lat = 0
                        for (i in 0 until count) {
                            val packedLon = readVarUInt(blob, pos)
                            val nLon = packedLon.toInt()
                            pos = (packedLon ushr 32).toInt()
                            lon += (nLon ushr 1) xor -(nLon and 1)

                            val packedLat = readVarUInt(blob, pos)
                            val nLat = packedLat.toInt()
                            pos = (packedLat ushr 32).toInt()
                            lat += (nLat ushr 1) xor -(nLat and 1)

                            val x = ((lon / 1e6 - centreLon) * METRES_PER_LON).toFloat()
                            val y = ((centreLat - lat / 1e6) * METRES_PER_LAT).toFloat()
                            if (i == 0) target.moveTo(x, y) else target.lineTo(x, y)
                        }
                        if (kind in 1..4) target.close()
                    }
                }
                return paths
            } catch (t: Throwable) {
                recycleTileVectors(paths)
                throw t
            }
        }

        fun loadTileVectors(store: CityMap, key: StreetTileKey): Array<Path> =
            decodePaths(store, key.queryBounds(), key.centre(), key.detail)

        fun rasterizeTile(key: StreetTileKey, paths: Array<Path>, density: Density): StreetTile {
            val span = streetTileWorldMetres(key.zoomBand)
            val pixelsPerMetre = (STREET_TILE_PX / span).toFloat()
            val bitmap = Bitmap.createBitmap(STREET_TILE_PX, STREET_TILE_PX, Bitmap.Config.RGB_565)
            val image = bitmap.asImageBitmap()
            val size = STREET_TILE_PX.toFloat()
            CanvasDrawScope().draw(
                density,
                LayoutDirection.Ltr,
                Canvas(image),
                Size(size, size),
            ) {
                drawRect(if (key.dark) Color(0xFF202B26) else Color(0xFFE9EFE4))
                render(this, paths, center, pixelsPerMetre, key.dark)
            }
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            bitmap.prepareToDraw()
            return StreetTile(key, key.bounds(), image)
        }

        private fun render(
            scope: DrawScope,
            paths: Array<Path>,
            centreOnScreen: Offset,
            pixelsPerMetre: Float,
            dark: Boolean,
        ) =
            with(scope) {
                fun ink(day: Long, night: Long) = Color(if (dark) night else day)
                withTransform({
                    translate(centreOnScreen.x, centreOnScreen.y)
                    scale(pixelsPerMetre, pixelsPerMetre, Offset.Zero)
                }) {
                    fun fill(kind: Int, day: Long, night: Long) {
                        val path = paths[kind]
                        if (!path.isEmpty) drawPath(path, ink(day, night))
                    }
                    fun line(kind: Int, day: Long, night: Long, dp: Float) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val path = paths[kind]
                        if (path.isEmpty) return
                        drawPath(
                            path,
                            ink(day, night),
                            style = Stroke(dp.dp.toPx() / pixelsPerMetre, cap = StrokeCap.Round),
                        )
                    }
                    fill(3, 0xffe1e5dc, 0xff313a34)
                    fill(2, 0xffcddfc4, 0xff304635)
                    fill(1, 0xffb9dcea, 0xff28454b)
                    fill(4, 0xffd6cec0, 0xff485048)
                    line(0, 0xffc2c6ba, 0xff455147, 0.7f)
                    line(5, 0xff97c6d5, 0xff305962, 1.3f)
                    line(6, 0xfffafbf5, 0xff566258, 1.8f)
                    line(7, 0xffcdb79e, 0xff6c6053, 1f)
                    line(8, 0xff91c1a2, 0xff507c68, 1.6f)
                    line(9, 0xfffcf5d5, 0xff807853, 2.3f)
                    line(10, 0xffebcd85, 0xff928253, 2.8f)
                    line(11, 0xffa2aaa9, 0xff65716d, 1.1f)
                    line(12, 0xffb9a6ac, 0xff695e65, 0.7f)
                }
            }
    }
}

internal class StreetTile(
    val key: StreetTileKey,
    val bounds: GeoBounds,
    val image: ImageBitmap,
)

internal class StreetScene(
    val tiles: List<StreetTile>,
    val labels: List<MapPlace>,
) {
    // visibleTileKeys emits the complete rectangle from south-west to north-east.
    fun covers(view: GeoBounds): Boolean {
        if (tiles.isEmpty()) return false
        val sw = tiles.first().bounds
        val ne = tiles.last().bounds
        return sw.west <= view.west && sw.south <= view.south &&
            ne.east >= view.east && ne.north >= view.north
    }
}
