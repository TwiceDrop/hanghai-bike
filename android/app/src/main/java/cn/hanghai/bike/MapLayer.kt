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

internal data class LayerKey(val centre: GeoPoint, val bounds: GeoBounds, val detail: Int) {
    companion object {
        fun forStreetView(centre: GeoPoint, width: Double, ratio: Double): LayerKey? {
            if (width >= 18_000 || ratio <= 0.0) return null
            val bucket = 2.0.pow(floor(ln(width) / ln(2.0)))
            val step = bucket / 2
            val x = step / METRES_PER_LON
            val y = step / METRES_PER_LAT
            val p = GeoPoint((floor(centre.lon / x) + 0.5) * x, (floor(centre.lat / y) + 0.5) * y)
            val w = (bucket + step) / METRES_PER_LON
            val h = (bucket * ratio + step) / METRES_PER_LAT
            return LayerKey(
                p,
                GeoBounds(p.lon - w, p.lat - h, p.lon + w, p.lat + h),
                streetDetailForWidth(width),
            )
        }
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

        private fun decodePaths(
            store: CityMap,
            bounds: GeoBounds,
            centre: GeoPoint,
            detail: Int,
        ): Array<Path> {
            val paths = acquirePaths()
            try {
                store.geometry(bounds, detail) { kind, blob ->
                    var pos = 0
                    fun uint(): Int {
                        var result = 0
                        var shift = 0
                        while (true) {
                            val byte = blob[pos++].toInt() and 255
                            result = result or ((byte and 127) shl shift)
                            if (byte < 128) return result
                            shift += 7
                        }
                    }
                    fun delta(): Int {
                        val n = uint()
                        return (n ushr 1) xor -(n and 1)
                    }
                    while (pos < blob.size) {
                        val count = uint()
                        var lon = 0
                        var lat = 0
                        repeat(count) { i ->
                            lon += delta()
                            lat += delta()
                            val x = ((lon / 1e6 - centre.lon) * METRES_PER_LON).toFloat()
                            val y = ((centre.lat - lat / 1e6) * METRES_PER_LAT).toFloat()
                            if (i == 0) paths[kind].moveTo(x, y) else paths[kind].lineTo(x, y)
                        }
                        if (kind in 1..4) paths[kind].close()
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
                    fun line(kind: Int, day: Long, night: Long, dp: Float) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        drawPath(
                            paths[kind],
                            ink(day, night),
                            style = Stroke(dp.dp.toPx() / pixelsPerMetre, cap = StrokeCap.Round),
                        )
                    }
                    drawPath(paths[3], ink(0xffe1e5dc, 0xff313a34))
                    drawPath(paths[2], ink(0xffcddfc4, 0xff304635))
                    drawPath(paths[1], ink(0xffb9dcea, 0xff28454b))
                    drawPath(paths[4], ink(0xffd6cec0, 0xff485048))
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
        val sw = tiles.first().bounds
        val ne = tiles.last().bounds
        return sw.west <= view.west && sw.south <= view.south &&
            ne.east >= view.east && ne.north >= view.north
    }
}
