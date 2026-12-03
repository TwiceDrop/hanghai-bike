package cn.hanghai.bike

import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Typeface
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

// The overview PNG is georeferenced to this rectangle. Imported points and panning
// also cover the additional area west and north of the image.
private val overviewBounds = GeoBounds(118.20, 28.98, 121.15, 30.82)
internal val regionalBounds = overviewBounds.copy(west = 118.0, north = 31.0)

private val scaleLengths =
    intArrayOf(5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000, 50000, 100000)

val HangzhouGreen = Color(0xFF186A55)
val HainingPurple = Color(0xFF694C93)
val TransferOrange = Color(0xFF9C5522)

fun rideColor(city: String): Color = if (city == "杭州") HangzhouGreen else HainingPurple

internal data class Camera(val centre: GeoPoint, val widthMetres: Double) {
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

    // Compose reports the centroid from before this event's pan; the fingers now sit at focus +
    // pan.
    fun move(focus: Offset, pan: Offset, zoom: Float, size: IntSize): Camera {
        if (size.width <= 0 || size.height <= 0 || !zoom.isFinite() || zoom <= 0f) return this
        val width = (widthMetres / zoom).coerceIn(80.0, 800_000.0)
        val nextScale = width / size.width
        val scaleChange = (widthMetres - width) / size.width
        val dx = (focus.x - size.width / 2.0) * scaleChange - pan.x * nextScale
        val dy = (focus.y - size.height / 2.0) * scaleChange - pan.y * nextScale
        return Camera(
            GeoPoint(
                (centre.lon + dx / METRES_PER_LON).coerceIn(
                    regionalBounds.west,
                    regionalBounds.east,
                ),
                (centre.lat - dy / METRES_PER_LAT).coerceIn(
                    regionalBounds.south,
                    regionalBounds.north,
                ),
            ),
            width,
        )
    }

    fun zoomBy(factor: Float, size: IntSize) =
        move(Offset(size.width / 2f, size.height / 2f), Offset.Zero, factor, size)

    companion object {
        fun fit(bounds: GeoBounds, size: IntSize): Camera {
            val ratio = if (size.height == 0) 1.45 else size.width.toDouble() / size.height
            val width = (bounds.east - bounds.west) * METRES_PER_LON
            val height = (bounds.north - bounds.south) * METRES_PER_LAT
            return Camera(
                GeoPoint((bounds.west + bounds.east) / 2, (bounds.north + bounds.south) / 2),
                (max(width, height * ratio) * 1.24 + 520).coerceIn(650.0, 800_000.0),
            )
        }
    }
}

internal fun shouldShowAllStations(
    hasBothEndpoints: Boolean,
    picking: String?,
    showStationsOverride: Boolean?,
): Boolean =
    when {
        picking != null -> true
        showStationsOverride != null -> showStationsOverride
        else -> !hasBothEndpoints
    }

internal fun routeLegStrokeColor(baseColor: Color, focused: Boolean, dark: Boolean): Color {
    if (focused) return baseColor
    // Blend toward a neutral slate tone so dimmed non-active segments stay clearly legible without competing with the active leg.
    val mutedTarget = if (dark) Color(0xFF4B5751) else Color(0xFF8C9790)
    return lerp(baseColor, mutedTarget, 0.55f)
}

internal fun legGeoBounds(leg: JourneyLeg): GeoBounds {
    val pts = leg.path.points
    return if (pts.isEmpty()) GeoBounds.enclosing(listOf(leg.from.point, leg.to.point))
    else GeoBounds.enclosing(pts + listOf(leg.from.point, leg.to.point))
}

private fun fitCameraInSafeArea(bounds: GeoBounds, viewSize: IntSize, density: Density): Camera {
    val right = with(density) { 48.dp.roundToPx() }.coerceAtMost(viewSize.width / 3)
    val top = with(density) { 48.dp.roundToPx() }.coerceAtMost(viewSize.height / 3)
    val bottom = with(density) { 20.dp.roundToPx() }.coerceAtMost(viewSize.height / 4)
    val area =
        IntSize(
            (viewSize.width - right).coerceAtLeast(1),
            (viewSize.height - top - bottom).coerceAtLeast(1),
        )
    val fit = Camera.fit(bounds, area)
    val metresPerPixel = fit.widthMetres / area.width
    return Camera(
        GeoPoint(
            fit.centre.lon + right * metresPerPixel / (2 * METRES_PER_LON),
            fit.centre.lat + (top - bottom) * metresPerPixel / (2 * METRES_PER_LAT),
        ),
        (metresPerPixel * viewSize.width).coerceIn(80.0, 800_000.0),
    )
}

@Composable
internal fun RouteMap(
    store: CityMap?,
    stations: StationOverview,
    origin: Place?,
    destination: Place?,
    route: Journey?,
    onPick: (GeoPoint) -> Unit,
    onStation: (Station) -> Unit,
    modifier: Modifier = Modifier,
    picking: String? = null,
    location: GeoPoint? = null,
    avoidedStations: Set<String> = emptySet(),
    highlightedLeg: Int? = null,
    labelStore: CityMap? = store,
    cameraRequest: Int = 0,
    onReportMissing: (GeoPoint) -> Unit = {},
    reportPoint: GeoPoint? = null,
    taxiPreview: MixedOptionKey? = null,
    taxiRoad: DriveEstimate? = null,
    previewLegs: List<VisualLeg>? = null,
    routeFocused: Boolean = false,
    mapResizing: Boolean = false,
) {
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    val hasBothEndpoints = origin != null && destination != null
    var showStationsOverride by remember { mutableStateOf<Boolean?>(null) }
    val showAllStations = shouldShowAllStations(hasBothEndpoints, picking, showStationsOverride)
    val routeSelection =
        (taxiPreview?.let { it to taxiRoad?.points } ?: route)?.let { it to routeFocused }
    val hasRoute = routeSelection != null
    val overviewLegs = remember(previewLegs, route) { previewLegs ?: route?.visualLegs().orEmpty() }
    val routeBounds =
        remember(overviewLegs, origin, destination, stations) {
            when {
                overviewLegs.isNotEmpty() -> GeoBounds.enclosing(
                    overviewLegs.flatMap { it.points + listOf(it.from.point, it.to.point) }
                )
                origin != null && destination != null ->
                    GeoBounds.enclosing(listOf(origin.point, destination.point))
                else -> stations.bounds
            }
        }
    var camera by remember { mutableStateOf(Camera.fit(stations.bounds, viewSize)) }
    var touching by remember { mutableStateOf(false) }
    val animScope = rememberCoroutineScope()
    var cameraAnimJob by remember { mutableStateOf<Job?>(null) }
    val lines = remember(overviewLegs) { overviewLegs.map(::ProjectedLeg) }
    val focus = highlightedLeg?.takeIf { taxiPreview == null && it in lines.indices }
    val legWeights =
        key(routeSelection) {
            lines.mapIndexed { index, _ ->
                animateFloatAsState(
                    targetValue = if (focus == null || index == focus) 1f else 0f,
                    animationSpec = tween(durationMillis = 220),
                    label = "legFocus$index",
                )
            }
        }
    // Draw the focused leg last where a route doubles back over the same road.
    val lineOrder = remember(lines, focus) { lines.indices.sortedBy { it == focus }.toIntArray() }
    val hold by rememberUpdatedState(onReportMissing)
    val pick by rememberUpdatedState(onPick)
    val selectStation by rememberUpdatedState(onStation)
    var coincident by remember(stations) { mutableStateOf(emptyList<Station>()) }
    val dark = isSystemInDarkTheme()
    val resources = LocalContext.current.resources
    val density = LocalDensity.current
    // Fit the route into the area between the station legend and the right-hand controls.
    val routeCamera =
        remember(routeBounds, viewSize, density) { fitCameraInSafeArea(routeBounds, viewSize, density) }
    val focusCamera =
        remember(lines, focus, viewSize, density, routeCamera) {
            if (focus != null) fitCameraInSafeArea(lines[focus].leg.bounds(), viewSize, density)
            else routeCamera
        }
    var userMoved by remember { mutableStateOf(false) }
    var showingNearby by remember { mutableStateOf(false) }
    var lastCheckedLocation by remember(stations) { mutableStateOf<GeoPoint?>(null) }
    var nearby by remember(stations) { mutableStateOf<Pair<GeoPoint, Double>?>(null) }
    LaunchedEffect(location, stations) {
        val here = location
        if (here == null || !regionalBounds.contains(here)) {
            lastCheckedLocation = null
            nearby = null
            return@LaunchedEffect
        }
        val prev = lastCheckedLocation
        if (prev != null && prev.distanceTo(here) < 30.0) return@LaunchedEffect
        val computed =
            withContext(Dispatchers.Default) {
                stations.nearestDistance(here, 15_000.0)?.let { here to it }
            }
        lastCheckedLocation = here
        nearby = computed
    }
    val hasViewport = viewSize.width > 0 && viewSize.height > 0
    fun animateCameraTo(target: Camera) {
        cameraAnimJob?.cancel()
        if (touching) return
        if (!hasViewport || camera.widthMetres <= 0 || target.widthMetres <= 0) {
            camera = target
            return
        }
        val start = camera
        if (
            start.centre.distanceTo(target.centre) < 5.0 &&
                abs(ln(start.widthMetres) - ln(target.widthMetres)) < 0.02
        ) {
            camera = target
            return
        }
        val startLogW = ln(start.widthMetres)
        val targetLogW = ln(target.widthMetres)
        cameraAnimJob =
            animScope.launch {
                val progress = Animatable(0f)
                progress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 340, easing = FastOutSlowInEasing),
                ) {
                    val t = value
                    camera =
                        Camera(
                            GeoPoint(
                                start.centre.lon + (target.centre.lon - start.centre.lon) * t,
                                start.centre.lat + (target.centre.lat - start.centre.lat) * t,
                            ),
                            exp(startLogW + (targetLogW - startLogW) * t).coerceIn(80.0, 800_000.0),
                        )
                }
            }
    }
    var initialized by remember { mutableStateOf(false) }
    var focusedRoute by remember { mutableStateOf<Any?>(null) }
    var focusedPair by remember { mutableStateOf<Pair<Place?, Place?>?>(null) }
    var focusedLegState by remember { mutableStateOf<Int?>(null) }
    var beforePick by remember { mutableStateOf<Pair<Camera, Boolean>?>(null) }
    // A replacement catalog can move the endpoints and asynchronously replace the route.
    // Keep the viewport through both emissions, until a user requests another focus.
    val stationEdition = remember(stations) { Any() }
    val preserveViewport = remember(cameraRequest, picking) { stationEdition } !== stationEdition
    LaunchedEffect(hasViewport, routeSelection, origin, destination, picking, preserveViewport, mapResizing) {
        if (!hasViewport || mapResizing) return@LaunchedEffect
        if (!initialized) {
            camera =
                if (hasRoute || hasBothEndpoints) routeCamera
                else Camera.fit(stations.bounds, viewSize)
            initialized = true
        }
        val currentPair = origin to destination
        if (preserveViewport) {
            cameraAnimJob?.cancel()
            focusedPair = currentPair
            focusedRoute = routeSelection
            focusedLegState = focus
            return@LaunchedEffect
        }
        if (currentPair != focusedPair) showStationsOverride = null
        if (picking != null) {
            cameraAnimJob?.cancel()
            if (beforePick == null) beforePick = camera to showingNearby
            userMoved = true
            showingNearby = false
            val target =
                reportPoint ?: (if (picking == "起点") origin?.point else destination?.point)
                    ?: location
                    ?: origin?.point
                    ?: destination?.point
            if (target != null) camera = Camera(target, 3200.0)
        } else {
            if (hasRoute && routeSelection != focusedRoute) {
                showStationsOverride = null
                animateCameraTo(routeCamera)
                userMoved = true
                showingNearby = false
                focusedLegState = focus
            } else if (!hasRoute && hasBothEndpoints && (currentPair != focusedPair || focusedRoute != null)) {
                animateCameraTo(routeCamera)
                userMoved = true
                showingNearby = false
            } else {
                beforePick?.let { (saved, nearbyLabel) ->
                    camera = saved
                    showingNearby = nearbyLabel
                }
            }
            beforePick = null
            focusedRoute = routeSelection
            focusedPair = currentPair
        }
    }
    LaunchedEffect(hasViewport, focus, picking, preserveViewport) {
        if (preserveViewport || !hasViewport || picking != null || !hasRoute) return@LaunchedEffect
        if (focus != focusedLegState) {
            focusedLegState = focus
            animateCameraTo(focusCamera)
        }
    }
    LaunchedEffect(nearby, hasViewport, routeSelection, origin, destination, picking) {
        val (here, distance) = nearby ?: return@LaunchedEffect
        if (!preserveViewport && !userMoved && !hasRoute && !hasBothEndpoints && picking == null && hasViewport) {
            val ratio = max(1.0, viewSize.width.toDouble() / viewSize.height)
            camera = Camera(here, max(1500.0, distance * 3.5 * ratio))
            showingNearby = true
        }
    }
    val sizePx = Size(viewSize.width.toFloat(), viewSize.height.toFloat())
    val band by
        remember(viewSize, density) {
            derivedStateOf {
                if (touching || viewSize.width == 0) null
                else StationOverview.band(camera.widthMetres * density.density / viewSize.width)
            }
        }
    var level by remember(stations) { mutableStateOf<StationOverview.Level?>(null) }
    LaunchedEffect(stations, band, showAllStations) {
        if (!showAllStations) return@LaunchedEffect
        val zoomBand = band ?: return@LaunchedEffect
        level =
            withContext(Dispatchers.Default) {
                measureHome(HomeWork.Clusters) { stations.level(zoomBand) }
            }
    }
    val markerWindow = remember(stations) { StationOverview.MarkerWindow() }
    val markers =
        remember(viewSize, density, stations, markerWindow) {
            derivedStateOf {
                if (viewSize.width == 0) VisibleMarkers()
                else {
                    val view = camera.bounds(sizePx)
                    val pad = 18 * camera.widthMetres * density.density / viewSize.width
                    measureHome(HomeWork.Visible) {
                        val (all, displaced) = markerWindow.query(level, view, pad)
                        VisibleMarkers(all, displaced)
                    }
                }
            }
        }
    val visibleMarkers by rememberUpdatedState(markers)
    val countPaint =
        remember(density) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                textSize = with(density) { 10.dp.toPx() }
                textAlign = Paint.Align.CENTER
                typeface = Typeface.DEFAULT_BOLD
            }
        }
    val pinPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
    }
    val labelPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val labelPlacementScratch = remember { ArrayList<Offset>(16) }
    val showStationsState by rememberUpdatedState(showAllStations)
    val styles = remember(density) { RouteStrokes() }
    val avoidedRing =
        remember(density) {
            with(density) {
                Stroke(
                    2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx())),
                )
            }
        }
    val widthPx = viewSize.width
    val tileCache = remember(store, density, dark) { LruCache<StreetTileKey, StreetTile>(64) }
    val labelCache = remember(labelStore, stations) { LruCache<LayerKey, List<MapPlace>>(6) }
    var labels by remember(labelCache) { mutableStateOf(emptyList<MapPlace>()) }
    var scene by remember(tileCache) { mutableStateOf<StreetScene?>(null) }
    var overviewImage by remember(resources, dark) { mutableStateOf<ImageBitmap?>(null) }
    val needsOverview by
        remember(viewSize) {
            derivedStateOf {
                if (camera.widthMetres >= 18_000 || viewSize.width <= 0 || viewSize.height <= 0) {
                    true
                } else {
                    val view = camera.bounds(Size(viewSize.width.toFloat(), viewSize.height.toFloat()))
                    scene?.covers(view) != true
                }
            }
        }
    LaunchedEffect(resources, dark, needsOverview) {
        if (needsOverview) {
            if (overviewImage == null) {
                overviewImage =
                    withContext(Dispatchers.IO) {
                        BitmapFactory.decodeResource(
                                resources,
                                if (dark) R.drawable.overview_night else R.drawable.overview_day,
                                BitmapFactory.Options().apply {
                                    inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                                },
                            )
                            .asImageBitmap()
                    }
            }
        } else if (overviewImage != null) {
            delay(12_000)
            overviewImage = null
        }
    }
    LaunchedEffect(labelCache, widthPx, viewSize.height) {
        val source = labelStore ?: return@LaunchedEffect
        if (widthPx == 0 || viewSize.height == 0) return@LaunchedEffect
        val aspect = viewSize.height / widthPx.toDouble()
        snapshotFlow {
            if (touching || camera.widthMetres >= 18_000) null
            else LayerKey.forStreetView(camera.centre, camera.widthMetres, aspect)
        }.collectLatest { key ->
            if (key == null) return@collectLatest
            labels = labelCache.get(key) ?: run {
                delay(80)
                runInterruptible(Dispatchers.IO) {
                    measureHome(HomeWork.Layer) { source.labels(key.bounds, 450) }
                }.also { labelCache.put(key, it) }
            }
        }
    }
    LaunchedEffect(tileCache, widthPx, viewSize.height) {
        val mapStore = store ?: return@LaunchedEffect
        if (widthPx == 0 || viewSize.height == 0) return@LaunchedEffect
        val viewportSize = Size(widthPx.toFloat(), viewSize.height.toFloat())
        suspend fun rasterizeBatch(
            decoded: List<Pair<StreetTileKey, Array<Path>>>,
            recordWork: Boolean,
        ) {
            val built =
                coroutineScope {
                    decoded.map { (tileKey, vectors) ->
                        async(Dispatchers.Default) {
                            try {
                                runInterruptible {
                                    if (recordWork) {
                                        measureHome(HomeWork.Layer) {
                                            MapLayer.rasterizeTile(tileKey, vectors, density)
                                        }
                                    } else {
                                        MapLayer.rasterizeTile(tileKey, vectors, density)
                                    }
                                }
                            } finally {
                                MapLayer.recycleTileVectors(vectors)
                            }
                        }
                    }.awaitAll()
                }
            for (tile in built) tileCache.put(tile.key, tile)
        }
        snapshotFlow {
            if (touching || camera.widthMetres >= 18_000) emptyList()
            else visibleTileKeys(camera.bounds(viewportSize), camera.widthMetres, dark = dark)
        }.collectLatest { wanted ->
            if (wanted.isEmpty()) return@collectLatest
            val cachedTiles = expandCachedTiles(wanted, tileCache::get)
            if (cachedTiles != null) {
                scene = StreetScene(cachedTiles)
            } else {
                delay(80)
                val missing = wanted.filter { tileCache.get(it) == null }
                val decoded = runInterruptible(Dispatchers.IO) {
                    missing.map { tileKey ->
                        tileKey to measureHome(HomeWork.Layer) { MapLayer.loadTileVectors(mapStore, tileKey) }
                    }
                }
                rasterizeBatch(decoded, recordWork = true)
                scene = StreetScene(checkNotNull(expandCachedTiles(wanted, tileCache::get)))
            }
            val prefetch = ringPrefetchKeys(wanted).filter { tileCache.get(it) == null }
            if (prefetch.isNotEmpty()) {
                delay(120)
                val ringVectors =
                    runInterruptible(Dispatchers.IO) {
                        prefetch.map { tileKey ->
                            tileKey to MapLayer.loadTileVectors(mapStore, tileKey)
                        }
                    }
                rasterizeBatch(ringVectors, recordWork = false)
                expandCachedTiles(wanted, tileCache::get)?.let { expanded ->
                    scene = StreetScene(expanded)
                }
            }
        }
    }
    if (coincident.isNotEmpty()) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { coincident = emptyList() },
            title = { Text("此处的还车点") },
            text = {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.height(230.dp)) {
                    items(coincident.size) { i ->
                        val station = coincident[i]
                        androidx.compose.material3.TextButton(
                            onClick = {
                                coincident = emptyList()
                                selectStation(station)
                            }
                        ) {
                            Text("${station.displayName} · ${station.number ?: station.city}")
                        }
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { coincident = emptyList() }) {
                    Text("关闭")
                }
            },
        )
    }
    Box(modifier.clip(RoundedCornerShape(29.dp))) {
        Canvas(
            Modifier.fillMaxSize()
                .onSizeChanged { viewSize = it }
                .semantics {
                    contentDescription = "还车点地图，共 ${stations.active.size} 个站，点数字放大"
                    if (routeFocused) stateDescription = when {
                        taxiPreview != null -> "地图路线 · ${taxiPreview.template.title}"
                        (route?.fare ?: 0) > 0 -> "地图路线 · 轨道接驳 ${route?.fare} 元"
                        else -> "地图路线 · 纯步骑"
                    }
                }
                .pointerInput(Unit) {
                    // Observe contact lifetime without consuming the tap or the parent's unconsumed
                    // drags.
                    try {
                        awaitEachGesture {
                            awaitFirstDown(
                                requireUnconsumed = false,
                                pass = PointerEventPass.Initial,
                            )
                            cameraAnimJob?.cancel()
                            userMoved = true
                            touching = true
                            val trace = HomePerformance.timeline
                            val gesture = trace?.begin(HomeWork.Gesture)
                            try {
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Final)
                                } while (event.changes.any { it.pressed })
                            } finally {
                                if (gesture != null) trace.end(gesture)
                            }
                            touching = false
                        }
                    } finally {
                        touching = false
                    }
                }
                .pointerInput(Unit) {
                    detectTransformGestures { previousCentroid, pan, zoom, _ ->
                        cameraAnimJob?.cancel()
                        showingNearby = false
                        camera = camera.move(previousCentroid, pan, zoom, size)
                    }
                }
                .pointerInput(stations, reportPoint != null) {
                    detectMapPresses(
                        onTap = { tapped ->
                            val viewport = Size(size.width.toFloat(), size.height.toFloat())
                            val hit =
                                if (reportPoint == null && showStationsState)
                                    visibleMarkers.value.all
                                        .asSequence()
                                        .map { label ->
                                            label to
                                                (camera.offset(label.position, viewport) - tapped)
                                                    .getDistance()
                                        }
                                        .filter { (label, distance) ->
                                            distance <= (label.marker.radiusDp + 6).dp.toPx()
                                        }
                                        .minByOrNull { it.second }
                                        ?.first
                                        ?.marker
                                else null
                            when {
                                hit == null -> pick(camera.coordinate(tapped, viewport))
                                hit.count == 1 -> selectStation(checkNotNull(hit.single))
                                hit.terminal || camera.widthMetres <= 81 ->
                                    coincident = hit.stations()
                                else -> {
                                    cameraAnimJob?.cancel()
                                    camera =
                                        Camera(
                                            hit.centre,
                                            (camera.widthMetres * .40).coerceAtLeast(80.0),
                                        )
                                }
                            }
                        },
                        onHold = { pressed ->
                            if (reportPoint == null) hold(camera.coordinate(pressed, Size(size.width.toFloat(), size.height.toFloat())))
                        },
                    )
                }
        ) {
            measureHome(HomeWork.MapDraw) {
                drawRect(if (dark) Color(0xFF202B26) else Color(0xFFE9EFE4))
                val view = camera.bounds(size)
                val currentScene = scene?.takeIf { camera.widthMetres < 18_000 }
                val covered = currentScene?.covers(view) == true
                if (!covered)
                    overviewImage?.let { image ->
                        val corner =
                            camera.offset(GeoPoint(overviewBounds.west, overviewBounds.north), size)
                        val other =
                            camera.offset(GeoPoint(overviewBounds.east, overviewBounds.south), size)
                        drawImage(
                            image,
                            dstOffset = IntOffset(corner.x.roundToInt(), corner.y.roundToInt()),
                            dstSize =
                                IntSize(
                                    (other.x - corner.x).roundToInt().coerceAtLeast(1),
                                    (other.y - corner.y).roundToInt().coerceAtLeast(1),
                                ),
                        )
                    }
                if (currentScene != null) {
                    measureHome(HomeWork.Streets) {
                        for (tile in currentScene.tiles) {
                            if (tile.bounds.east < view.west || tile.bounds.west > view.east ||
                                tile.bounds.north < view.south || tile.bounds.south > view.north
                            ) continue
                            val tl =
                                camera.offset(GeoPoint(tile.bounds.west, tile.bounds.north), size)
                            val br =
                                camera.offset(GeoPoint(tile.bounds.east, tile.bounds.south), size)
                            val left = floor(tl.x).toInt()
                            val top = floor(tl.y).toInt()
                            val right = ceil(br.x).toInt().coerceAtLeast(left + 1)
                            val bottom = ceil(br.y).toInt().coerceAtLeast(top + 1)
                            drawImage(
                                tile.image,
                                dstOffset = IntOffset(left, top),
                                dstSize = IntSize(right - left, bottom - top),
                            )
                        }
                    }
                }
                measureHome(HomeWork.Labels) {
                    drawLabels(
                        labelPaint,
                        labelPlacementScratch,
                        if (camera.widthMetres < 18_000) labels else emptyList(),
                        camera,
                        view,
                        origin?.let { camera.offset(it.point, size) } ?: Offset.Unspecified,
                        destination?.let { camera.offset(it.point, size) } ?: Offset.Unspecified,
                        dark,
                    )
                    if (showAllStations) {
                        val visible = markers.value
                        val pad = 18.dp.toPx() * camera.widthMetres / size.width
                        val cull =
                            GeoBounds(
                                view.west - pad / METRES_PER_LON,
                                view.south - pad / METRES_PER_LAT,
                                view.east + pad / METRES_PER_LON,
                                view.north + pad / METRES_PER_LAT,
                            )
                        for ((marker, position) in visible.displaced) {
                            if (!cull.contains(position) && !cull.contains(marker.centre)) continue
                            drawLine(
                                rideColor(marker.city),
                                camera.offset(marker.centre, size),
                                camera.offset(position, size),
                                1.dp.toPx(),
                            )
                        }
                        for ((marker, position) in visible.all) {
                            if (!cull.contains(position)) continue
                            val pos = camera.offset(position, size)
                            val radius = marker.radiusDp.dp.toPx()
                            drawCircle(Color.White, radius + 1.dp.toPx(), pos)
                            drawCircle(rideColor(marker.city), radius, pos)
                            if (avoidedStations.isNotEmpty() && marker.single?.id in avoidedStations)
                                drawCircle(
                                    TransferOrange,
                                    radius + 3.dp.toPx(),
                                    pos,
                                    style = avoidedRing,
                                )
                            if (marker.count > 1)
                                drawContext.canvas.nativeCanvas.drawText(
                                    marker.count.toString(),
                                    pos.x,
                                    pos.y - (countPaint.ascent() + countPaint.descent()) / 2,
                                    countPaint,
                                )
                        }
                    }
                }
                if (lines.isNotEmpty())
                    measureHome(HomeWork.RouteDraw) {
                        val scale = (size.width / camera.widthMetres).toFloat()
                        styles.update(1.dp.toPx() / scale, touching)
                        val haloColor = if (dark) Color(0xFF141C18) else Color.White
                        val dimHaloColor = if (dark) Color(0xFF1A241E) else Color(0xFFF5F8F2)
                        for (index in lineOrder) {
                            val line = lines[index]
                            val isActiveOrOverview = focus == null || index == focus
                            val activeFactor =
                                legWeights.getOrNull(index)?.value
                                    ?: if (isActiveOrOverview) 1f else 0f
                            val leg = line.leg
                            val displayPath =
                                if (camera.widthMetres >= 18_000) line.regionalPath else line.path
                            val walking = leg.mode == RouteMode.Walk
                            val estimated = leg.schematic || leg.journeyLeg?.path?.straightLine == true
                            val baseColor = leg.mode.color(dark)
                            val dimmedColor = routeLegStrokeColor(baseColor, focused = false, dark = dark)
                            val strokeColor = lerp(dimmedColor, baseColor, activeFactor)
                            val minAlpha = if (dark) 0.56f else 0.58f
                            val alpha = minAlpha + (1f - minAlpha) * activeFactor
                            val centre = camera.offset(leg.from.point, size)
                            withTransform({
                                translate(centre.x, centre.y)
                                scale(scale, scale, Offset.Zero)
                            }) {
                                if (isActiveOrOverview && (!walking && !estimated || focus == index)) {
                                    drawPath(displayPath, haloColor, alpha = activeFactor, style = styles.outline)
                                } else if (focus != null) {
                                    drawPath(
                                        displayPath,
                                        dimHaloColor,
                                        alpha = 0.48f,
                                        style = styles.dimOutline,
                                    )
                                }
                                drawPath(
                                    displayPath,
                                    strokeColor,
                                    alpha = alpha,
                                    style =
                                        when {
                                            walking -> styles.walk
                                            estimated -> styles.estimate
                                            !isActiveOrOverview -> styles.dimRide
                                            else -> styles.ride
                                        },
                                )
                            }
                            val prevLeg = lines.getOrNull(index - 1)?.leg?.journeyLeg
                            val rental = leg.journeyLeg
                            if (
                                leg.mode == RouteMode.Bike &&
                                    (prevLeg == null ||
                                        (prevLeg.mode != TravelMode.Ride &&
                                            prevLeg.mode != TravelMode.Transfer &&
                                            !prevLeg.renewAfter)) &&
                                    origin?.point?.let { it.distanceTo(leg.from.point) > 15.0 } != false
                            ) {
                                drawPin(pinPaint, centre, RouteMode.Bike.color(dark), "借", 10f, alpha)
                            }
                            if (rental?.renewAfter == true)
                                drawPin(pinPaint, camera.offset(leg.to.point, size), RouteMode.Bike.color(dark), "借", 10f, alpha)
                            if (rental?.mode == TravelMode.Transfer)
                                drawPin(pinPaint, centre, RouteMode.Walk.color(dark), "换", 10f, alpha)
                        }
                        val railTint = RouteMode.Rail.color(dark)
                        for ((index, leg) in overviewLegs.withIndex()) {
                            if (leg.mode != RouteMode.Rail) continue
                            if (overviewLegs.getOrNull(index - 1)?.mode != RouteMode.Rail &&
                                origin?.point?.distanceTo(leg.from.point)?.let { it > 15.0 } != false
                            ) drawPin(pinPaint, camera.offset(leg.from.point, size), railTint, "乘", 9f)
                            if (overviewLegs.getOrNull(index + 1)?.mode != RouteMode.Rail &&
                                destination?.point?.distanceTo(leg.to.point)?.let { it > 15.0 } != false
                            ) drawPin(pinPaint, camera.offset(leg.to.point, size), railTint, "出", 9f)
                        }
                        if (taxiPreview != null) {
                            val returnDock = overviewLegs.lastOrNull { it.mode == RouteMode.Bike }?.to
                            returnDock?.let {
                                drawPin(pinPaint, camera.offset(it.point, size), RouteMode.Bike.color(dark), "还", 10f)
                            }
                            for (leg in overviewLegs) {
                                if (leg.mode != RouteMode.Taxi) continue
                                val tint = RouteMode.Taxi.color(dark)
                                if (origin?.point?.distanceTo(leg.from.point)?.let { it > 15.0 } != false)
                                    drawPin(pinPaint, camera.offset(leg.from.point, size), tint, "上", 10f)
                                if (destination?.point?.distanceTo(leg.to.point)?.let { it > 15.0 } != false)
                                    drawPin(pinPaint, camera.offset(leg.to.point, size), tint, "下", 10f)
                            }
                        }
                    }
                if (taxiPreview == null) {
                    route?.takeIf(::shouldShowReturnPin)?.returnStation?.let {
                        drawPin(pinPaint, camera.offset(it.point, size), RouteMode.Bike.color(dark), "还", 10f)
                    }
                }
                location?.let {
                    val at = camera.offset(it, size)
                    drawCircle(Color.White, 6.dp.toPx(), at)
                    drawCircle(Color(0xff1679dc), 4.dp.toPx(), at)
                }
                origin?.let {
                    drawPin(
                        pinPaint,
                        camera.offset(it.point, size),
                        Endpoint.Origin.tint,
                        Endpoint.Origin.mark,
                        11f,
                    )
                }
                destination?.let {
                    drawPin(
                        pinPaint,
                        camera.offset(it.point, size),
                        Endpoint.Destination.tint,
                        Endpoint.Destination.mark,
                        11f,
                    )
                }
                val metres = scaleLengths.lastOrNull { it < camera.widthMetres / 3 } ?: 5
                val scale = size.width * metres.toFloat() / camera.widthMetres.toFloat()
                val x = 13.dp.toPx()
                val y = size.height - 37.dp.toPx()
                val ink = if (dark) Color(0xFFE6EEE6) else Color(0xFF536359)
                drawLine(ink, Offset(x, y), Offset(x + scale, y), 1.2.dp.toPx())
                drawLine(ink, Offset(x, y - 3.dp.toPx()), Offset(x, y), 1.2.dp.toPx())
                drawLine(
                    ink,
                    Offset(x + scale, y - 3.dp.toPx()),
                    Offset(x + scale, y),
                    1.2.dp.toPx(),
                )
                drawMapText(
                    labelPaint,
                    if (metres >= 1000) "${metres / 1000} km" else "$metres m",
                    Offset(x, y - 6.dp.toPx()),
                    ink,
                    10f,
                )
            }
        }

        Surface(
            modifier =
                Modifier.align(Alignment.TopStart)
                    .padding(12.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .then(
                        if (hasBothEndpoints && picking == null)
                            Modifier.clickable { showStationsOverride = !showAllStations }
                        else Modifier
                    ),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            shape = RoundedCornerShape(18.dp),
        ) {
            Column(Modifier.padding(horizontal = 10.dp, vertical = 5.dp)) {
                Text(
                    when {
                        picking != null -> "点地图选择$picking"
                        !showAllStations -> if (hasRoute) "聚焦路线 · 显示站点" else "已选起终点 · 显示站点"
                        showingNearby -> "当前位置附近的还车点"
                        else -> "还车点 · ${stations.active.size}"
                    },
                    style = MaterialTheme.typography.labelMedium,
                )
                if (picking == null && showAllStations)
                    androidx.compose.foundation.layout.Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            "杭州 ${stations.hangzhou}",
                            color = if (dark) Color(0xff9dd9c4) else HangzhouGreen,
                            style = MaterialTheme.typography.labelSmall,
                        )
                        Text(
                            "海宁 ${stations.active.size - stations.hangzhou}",
                            color = if (dark) Color(0xffd4bcef) else HainingPurple,
                            style = MaterialTheme.typography.labelSmall,
                        )
                        if (hasBothEndpoints) {
                            Text(
                                "· 隐藏",
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
            }
        }
        Column(
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            MapButton("+", "放大地图") {
                cameraAnimJob?.cancel()
                userMoved = true
                showingNearby = false
                HomePerformance.event("放大地图")
                camera = camera.zoomBy(1.5f, viewSize)
            }
            MapButton("−", "缩小地图") {
                cameraAnimJob?.cancel()
                userMoved = true
                showingNearby = false
                HomePerformance.event("缩小地图")
                camera = camera.zoomBy(1 / 1.5f, viewSize)
            }
            Spacer(Modifier.height(1.dp))
            MapButton("全", "查看全部还车点") {
                cameraAnimJob?.cancel()
                showStationsOverride = true
                userMoved = true
                showingNearby = false
                HomePerformance.event("地图全览")
                camera = Camera.fit(stations.bounds, viewSize)
            }
            if (hasRoute)
                MapButton("线", "显示整条路线") {
                    showStationsOverride = false
                    animateCameraTo(routeCamera)
                }
        }
        Row(
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .padding(start = 12.dp, end = 54.dp, bottom = 7.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                "© OpenStreetMap contributors",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall,
                color = if (dark) Color(0xFFD3DED5) else Color(0xFF506159),
            )
            if (taxiPreview != null && picking == null) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = .92f),
                ) {
                    Text(
                        if (taxiRoad == null) "打车段示意" else "打车道路 · ${taxiRoad.title}",
                        Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        color = RouteMode.Taxi.color(dark),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 2,
                    )
                }
            }
        }
    }
}

@Composable
private fun MapButton(symbol: String, label: String, pressed: () -> Unit) {
    FilledTonalIconButton(
        onClick = pressed,
        modifier = Modifier.size(34.dp).semantics { contentDescription = label },
        shape = RoundedCornerShape(11.dp),
    ) {
        Text(symbol, style = MaterialTheme.typography.titleMedium)
    }
}

private class ProjectedLeg(val leg: VisualLeg) {
    val path = project(1)
    val regionalPath =
        if (leg.points.size <= 128) path else project((leg.points.size + 126) / 127)

    private fun project(stride: Int) =
        Path().apply {
            val points = leg.points.ifEmpty { listOf(leg.from.point, leg.to.point) }
            fun x(p: GeoPoint) = ((p.lon - leg.from.point.lon) * METRES_PER_LON).toFloat()
            fun y(p: GeoPoint) = ((leg.from.point.lat - p.lat) * METRES_PER_LAT).toFloat()
            if (points.isNotEmpty()) {
                moveTo(x(points.first()), y(points.first()))
                for (i in stride until points.lastIndex step stride) lineTo(
                    x(points[i]),
                    y(points[i]),
                )
                lineTo(x(points.last()), y(points.last()))
            }
        }
}

private fun DrawScope.drawPin(
    paint: Paint,
    point: Offset,
    tint: Color,
    label: String,
    radius: Float,
    alpha: Float = 1f,
) {
    if (point.x !in -30f..size.width + 30f || point.y !in -30f..size.height + 30f) return
    drawCircle(
        Color(0xFF21392D).copy(alpha = 0.18f * alpha),
        (radius + 1.7f).dp.toPx(),
        point + Offset(0f, 2.dp.toPx()),
    )
    drawCircle(Color.White, (radius + 1.65f).dp.toPx(), point, alpha = alpha)
    drawCircle(tint, radius.dp.toPx(), point, alpha = alpha)
    paint.alpha = (255 * alpha).toInt()
    paint.textSize = (radius * 0.91f).dp.toPx()
    drawContext.canvas.nativeCanvas.drawText(
        label,
        point.x,
        point.y - (paint.descent() + paint.ascent()) / 2,
        paint,
    )
}

private fun DrawScope.drawLabels(
    labelPaint: Paint,
    placed: ArrayList<Offset>,
    labels: List<MapPlace>,
    camera: Camera,
    view: GeoBounds,
    origin: Offset,
    destination: Offset,
    dark: Boolean,
) {
    placed.clear()
    val color = if (dark) Color(0xFFC0CEC2) else Color(0xFF52685D)
    val dotColor = color.copy(alpha = 0.8f)
    val leftEdge = 22.dp.toPx()
    val rightEdge = size.width - 54.dp.toPx()
    val topEdge = 42.dp.toPx()
    val bottomEdge = size.height - 42.dp.toPx()
    val minColDx = 66.dp.toPx()
    val minColDy = 23.dp.toPx()
    val endpointPad = 32.dp.toPx()
    val dotRadius = 2.dp.toPx()
    val textDx = 4.dp.toPx()
    val textDy = -3.dp.toPx()
    for (label in labels) {
        if (!view.contains(label.place.point)) continue
        if (placed.size >= 15) break
        val p = camera.offset(label.place.point, size)
        if (p.x !in leftEdge..rightEdge || p.y !in topEdge..bottomEdge) continue
        if (
            placed.any { abs(it.x - p.x) < minColDx && abs(it.y - p.y) < minColDy } ||
                (origin.isSpecified && (origin - p).getDistance() < endpointPad) ||
                (destination.isSpecified && (destination - p).getDistance() < endpointPad)
        )
            continue
        placed.add(p)
        if (label.category == "交通") drawCircle(dotColor, dotRadius, p)
        drawMapText(
            labelPaint,
            label.place.name.take(12),
            p + Offset(textDx, textDy),
            color,
            if (label.category == "交通") 10f else 11f,
        )
    }
}

private fun DrawScope.drawMapText(
    paint: Paint,
    text: String,
    point: Offset,
    color: Color,
    size: Float,
) {
    paint.color = color.toArgb()
    paint.textSize = size.dp.toPx()
    drawContext.canvas.nativeCanvas.drawText(text, point.x, point.y, paint)
}

private data class VisibleMarkers(
    val all: List<StationOverview.Label> = emptyList(),
    val displaced: List<StationOverview.Label> = emptyList(),
)

internal fun shouldUpdateStroke(unit: Float, width: Float, touching: Boolean): Boolean =
    width != unit && (!touching || unit.isNaN() || abs(width - unit) > unit * 0.03f)

private class RouteStrokes {
    private var unit = Float.NaN
    lateinit var outline: Stroke
    lateinit var dimOutline: Stroke
    lateinit var ride: Stroke
    lateinit var dimRide: Stroke
    lateinit var walk: Stroke
    lateinit var estimate: Stroke

    fun update(width: Float, touching: Boolean) {
        if (!shouldUpdateStroke(unit, width, touching)) return
        unit = width
        val dash = PathEffect.dashPathEffect(floatArrayOf(4 * width, 3 * width))
        fun stroke(dp: Float, effect: PathEffect? = null) =
            Stroke(dp * width, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = effect)
        outline = stroke(7.2f)
        dimOutline = stroke(5.0f)
        ride = stroke(4.2f)
        dimRide = stroke(3.0f)
        walk = stroke(3.0f, dash)
        estimate = stroke(4.0f, dash)
    }
}
