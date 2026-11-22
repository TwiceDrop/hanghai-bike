package cn.hanghai.bike

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

private val scaleLengths =
    intArrayOf(5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000, 50000, 100000)

val HangzhouGreen = Color(0xFF186A55)
val HainingPurple = Color(0xFF694C93)
val TransferOrange = Color(0xFF9C5522)

fun rideColor(city: String): Color = if (city == "杭州") HangzhouGreen else HainingPurple

private data class Camera(val centre: GeoPoint, val widthMetres: Double) {
    fun offset(point: GeoPoint, size: Size): Offset {
        val scale = size.width / widthMetres
        return Offset(
            (size.width / 2 + (point.lon - centre.lon) * METRES_PER_LON * scale).toFloat(),
            (size.height / 2 - (point.lat - centre.lat) * METRES_PER_LAT * scale).toFloat(),
        )
    }

    fun coordinate(offset: Offset, size: Size): GeoPoint {
        val scale = widthMetres / size.width
        return GeoPoint(
            centre.lon + (offset.x - size.width / 2) * scale / METRES_PER_LON,
            centre.lat - (offset.y - size.height / 2) * scale / METRES_PER_LAT,
        )
    }

    fun bounds(size: Size): GeoBounds {
        val lower = coordinate(Offset(0f, size.height), size)
        val upper = coordinate(Offset(size.width, 0f), size)
        return GeoBounds(lower.lon, lower.lat, upper.lon, upper.lat)
    }

    fun move(pan: Offset, zoom: Float, width: Int): Camera {
        if (width <= 0) return this
        val scale = widthMetres / width
        return Camera(
            GeoPoint(
                (centre.lon - pan.x * scale / METRES_PER_LON).coerceIn(118.20, 121.15),
                (centre.lat + pan.y * scale / METRES_PER_LAT).coerceIn(28.98, 30.82),
            ),
            (widthMetres / zoom).coerceIn(80.0, 350_000.0),
        )
    }

    companion object {
        fun fit(points: List<GeoPoint>, size: IntSize): Camera {
            val bounds = GeoBounds.enclosing(points)
            val ratio = if (size.height == 0) 1.45 else size.width.toDouble() / size.height
            val width = (bounds.east - bounds.west) * METRES_PER_LON
            val height = (bounds.north - bounds.south) * METRES_PER_LAT
            return Camera(
                GeoPoint((bounds.west + bounds.east) / 2, (bounds.north + bounds.south) / 2),
                (max(width, height * ratio) * 1.24 + 520).coerceIn(650.0, 350_000.0),
            )
        }
    }
}

@Composable
fun RouteMap(
    store: CityMap,
    stations: List<Station>,
    origin: Place,
    destination: Place,
    route: Journey?,
    onPick: (GeoPoint) -> Unit,
    modifier: Modifier = Modifier,
    position: GeoPoint? = null,
    picking: String? = null,
) {
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    val points =
        remember(route, origin, destination) {
            route?.points ?: listOf(origin.point, destination.point)
        }
    var camera by remember { mutableStateOf(Camera.fit(points, viewSize)) }
    val lines = remember(route) { route?.legs.orEmpty().map(::ProjectedLeg) }
    val pick by rememberUpdatedState(onPick)
    val dark = isSystemInDarkTheme()
    LaunchedEffect(route, origin, destination, viewSize) { camera = Camera.fit(points, viewSize) }
    LaunchedEffect(position) { if (position != null) camera = Camera(position, 1100.0) }
    val key =
        LayerKey.forView(
            camera.centre,
            camera.widthMetres,
            viewSize.height.toDouble() / viewSize.width.coerceAtLeast(1),
        )
    val layer by
        produceState<MapLayer?>(null, store, key) {
            if (viewSize.width > 0)
                value =
                    runInterruptible(Dispatchers.Default) { MapLayer.load(store, key, stations) }
        }

    Box(modifier.clip(RoundedCornerShape(29.dp))) {
        Canvas(
            Modifier.fillMaxSize()
                .onSizeChanged { viewSize = it }
                .semantics { contentDescription = "离线骑行地图，双指缩放或拖动" }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        camera = camera.move(pan, zoom, size.width)
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { tapped ->
                            pick(
                                camera.coordinate(
                                    tapped,
                                    Size(size.width.toFloat(), size.height.toFloat()),
                                )
                            )
                        }
                    )
                }
        ) {
            drawRect(if (dark) Color(0xFF202B26) else Color(0xFFE9EFE4))
            val view = camera.bounds(size)
            layer?.let {
                it.render(
                    this,
                    camera.offset(it.key.centre, size),
                    (size.width / camera.widthMetres).toFloat(),
                    dark,
                )
            }

            if (camera.widthMetres < 8_500) {
                for (station in layer?.stations.orEmpty()) if (view.contains(station.point)) {
                    drawCircle(
                        color = rideColor(station.city).copy(alpha = 0.55f),
                        radius = 2.7.dp.toPx(),
                        center = camera.offset(station.point, size),
                    )
                }
            }

            val protected =
                listOf(camera.offset(origin.point, size), camera.offset(destination.point, size))
            drawLabels(layer?.labels.orEmpty(), camera, view, protected, dark)
            for (line in lines) {
                val leg = line.leg
                val walking = leg.mode != TravelMode.Ride
                val centre = camera.offset(leg.from.point, size)
                val scale = (size.width / camera.widthMetres).toFloat()
                withTransform({
                    translate(centre.x, centre.y)
                    scale(scale, scale, Offset.Zero)
                }) {
                    val dash =
                        if (walking)
                            PathEffect.dashPathEffect(
                                floatArrayOf(4.dp.toPx() / scale, 3.dp.toPx() / scale)
                            )
                        else null
                    if (!walking)
                        drawPath(
                            line.path,
                            Color.White,
                            style =
                                Stroke(
                                    7.dp.toPx() / scale,
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round,
                                ),
                        )
                    drawPath(
                        line.path,
                        if (walking) TransferOrange else rideColor(leg.city),
                        style =
                            Stroke(
                                (if (walking) 3.dp else 4.dp).toPx() / scale,
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                                pathEffect = dash,
                            ),
                    )
                }
                if (leg.mode == TravelMode.Transfer) drawPin(centre, TransferOrange, "换", 10f)
            }
            drawPin(camera.offset(origin.point, size), HangzhouGreen, "起", 13f)
            drawPin(camera.offset(destination.point, size), HainingPurple, "终", 13f)
            position?.let {
                drawCircle(Color.White, 8.dp.toPx(), camera.offset(it, size))
                drawCircle(Color(0xff1a73e8), 5.5.dp.toPx(), camera.offset(it, size))
            }

            val metres = scaleLengths.lastOrNull { it < camera.widthMetres / 3 } ?: 5
            val scale = size.width * metres.toFloat() / camera.widthMetres.toFloat()
            val x = 13.dp.toPx()
            val y = size.height - 37.dp.toPx()
            val ink = if (dark) Color(0xFFE6EEE6) else Color(0xFF536359)
            drawLine(ink, Offset(x, y), Offset(x + scale, y), 1.2.dp.toPx())
            drawLine(ink, Offset(x, y - 3.dp.toPx()), Offset(x, y), 1.2.dp.toPx())
            drawLine(ink, Offset(x + scale, y - 3.dp.toPx()), Offset(x + scale, y), 1.2.dp.toPx())
            drawMapText(
                if (metres >= 1000) "${metres / 1000} km" else "$metres m",
                Offset(x, y - 6.dp.toPx()),
                ink,
                10f,
            )
        }

        Surface(
            modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            shape = RoundedCornerShape(18.dp),
        ) {
            Text(
                picking?.let { "点地图选择$it" } ?: "离线地图",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Column(
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 27.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val reset = { camera = Camera.fit(points, viewSize) }
            MapButton("+", "放大地图") { camera = camera.move(Offset.Zero, 1.5f, viewSize.width) }
            MapButton("−", "缩小地图") { camera = camera.move(Offset.Zero, 1 / 1.5f, viewSize.width) }
            Spacer(Modifier.height(1.dp))
            MapButton("⌖", "显示整条路线", reset)
        }
        Text(
            "© OpenStreetMap contributors",
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 7.dp),
            style = MaterialTheme.typography.labelSmall,
            color = if (dark) Color(0xFFD3DED5) else Color(0xFF506159),
        )
    }
}

@Composable
private fun MapButton(symbol: String, label: String, pressed: () -> Unit) {
    FilledTonalIconButton(
        onClick = pressed,
        modifier = Modifier.size(38.dp).semantics { contentDescription = label },
        shape = RoundedCornerShape(13.dp),
    ) {
        Text(symbol, style = MaterialTheme.typography.titleLarge)
    }
}

private class ProjectedLeg(val leg: JourneyLeg) {
    val path =
        Path().apply {
            leg.path.points.forEachIndexed { i, p ->
                val x = ((p.lon - leg.from.point.lon) * METRES_PER_LON).toFloat()
                val y = ((leg.from.point.lat - p.lat) * METRES_PER_LAT).toFloat()
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
        }
}

private fun DrawScope.drawPin(point: Offset, tint: Color, label: String, radius: Float) {
    if (point.x !in -30f..size.width + 30f || point.y !in -30f..size.height + 30f) return
    drawCircle(
        Color(0xFF21392D).copy(alpha = 0.18f),
        (radius + 1.7f).dp.toPx(),
        point + Offset(0f, 2.dp.toPx()),
    )
    drawCircle(Color.White, (radius + 1.65f).dp.toPx(), point)
    drawCircle(tint, radius.dp.toPx(), point)
    val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.White.toArgb()
            textSize = (radius * 0.91f).dp.toPx()
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    drawContext.canvas.nativeCanvas.drawText(
        label,
        point.x,
        point.y - (paint.descent() + paint.ascent()) / 2,
        paint,
    )
}

private fun DrawScope.drawLabels(
    labels: List<MapPlace>,
    camera: Camera,
    view: GeoBounds,
    protected: List<Offset>,
    dark: Boolean,
) {
    val placed = ArrayList<Offset>()
    val color = if (dark) Color(0xFFC0CEC2) else Color(0xFF52685D)
    for (label in labels.asSequence().filter { view.contains(it.place.point) }) {
        if (placed.size >= 15) break
        val p = camera.offset(label.place.point, size)
        if (
            p.x !in 22.dp.toPx()..size.width - 54.dp.toPx() ||
                p.y !in 42.dp.toPx()..size.height - 42.dp.toPx()
        )
            continue
        if (
            placed.any { abs(it.x - p.x) < 66.dp.toPx() && abs(it.y - p.y) < 23.dp.toPx() } ||
                protected.any { (it - p).getDistance() < 32.dp.toPx() }
        )
            continue
        placed.add(p)
        if (label.category == "交通") drawCircle(color.copy(alpha = 0.8f), 2.dp.toPx(), p)
        drawMapText(
            label.place.name.take(12),
            p + Offset(4.dp.toPx(), -3.dp.toPx()),
            color,
            if (label.category == "交通") 10f else 11f,
        )
    }
}

private fun DrawScope.drawMapText(text: String, point: Offset, color: Color, size: Float) {
    val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color.toArgb()
            textSize = size.dp.toPx()
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
    drawContext.canvas.nativeCanvas.drawText(text, point.x, point.y, paint)
}
