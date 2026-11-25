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
            val detail =
                when {
                    width > 5000 -> 2
                    width > 800 -> 3
                    else -> 4
                }
            return LayerKey(p, GeoBounds(p.lon - w, p.lat - h, p.lon + w, p.lat + h), detail)
        }
    }
}

internal class MapLayer(val key: LayerKey, val paths: Array<Path>, val labels: List<MapPlace>) {
    companion object {
        fun load(store: CityMap, key: LayerKey): MapLayer {
            val paths = Array(13) { Path() }
            store.geometry(key.bounds, key.detail) { kind, blob ->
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
                        val x = ((lon / 1e6 - key.centre.lon) * METRES_PER_LON).toFloat()
                        val y = ((key.centre.lat - lat / 1e6) * METRES_PER_LAT).toFloat()
                        if (i == 0) paths[kind].moveTo(x, y) else paths[kind].lineTo(x, y)
                    }
                    if (kind in 1..4) paths[kind].close()
                }
            }
            return MapLayer(key, paths, store.labels(key.bounds, 450))
        }
    }

    fun raster(viewWidth: Int, density: Density, dark: Boolean): StreetRaster {
        val metres = (key.bounds.east - key.bounds.west) * METRES_PER_LON
        val height = (key.bounds.north - key.bounds.south) * METRES_PER_LAT
        // The key spans three bucket widths. Cap bitmap size below 1536 px to curb LRU bitmap churn on mobile.
        val scale = minOf(viewWidth * 1.8 / metres, 1536.0 / maxOf(metres, height))
        val w = ceil(metres * scale).toInt().coerceIn(1, 1536)
        val h = ceil(height * scale).toInt().coerceIn(1, 1536)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val image = bitmap.asImageBitmap()
        CanvasDrawScope().draw(
            density,
            LayoutDirection.Ltr,
            Canvas(image),
            Size(w.toFloat(), h.toFloat()),
        ) {
            drawRect(if (dark) Color(0xFF202B26) else Color(0xFFE9EFE4))
            render(this, center, scale.toFloat(), dark)
        }
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        bitmap.prepareToDraw()
        return StreetRaster(key, labels, image, scale.toFloat())
    }

    private fun render(
        scope: DrawScope,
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

internal class StreetRaster(
    val key: LayerKey,
    val labels: List<MapPlace>,
    val image: ImageBitmap,
    val pixelsPerMetre: Float,
)
