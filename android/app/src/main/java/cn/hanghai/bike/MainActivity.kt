package cn.hanghai.bike

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val Light =
    lightColorScheme(
        primary = Color(0xFF14674F),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFD2ECDD),
        onPrimaryContainer = Color(0xFF173B2B),
        secondary = Color(0xFF456456),
        secondaryContainer = Color(0xFFE3EEE4),
        onSecondaryContainer = Color(0xFF21392E),
        tertiary = Color(0xFF694C93),
        tertiaryContainer = Color(0xFFEDE3FA),
        onTertiaryContainer = Color(0xFF402865),
        background = Color(0xFFF3F6F0),
        onBackground = Color(0xFF19221B),
        surface = Color(0xFFFBFDF8),
        onSurface = Color(0xFF19221B),
        surfaceContainer = Color(0xFFEDF2EA),
        surfaceContainerLow = Color(0xFFF5F8F2),
        surfaceContainerHigh = Color(0xFFE6EDE4),
        surfaceContainerHighest = Color(0xFFDEE8DD),
        onSurfaceVariant = Color(0xFF4F6057),
        outlineVariant = Color(0xFFD2DCD0),
    )

private val Dark =
    darkColorScheme(
        primary = Color(0xFF9AD8BC),
        onPrimary = Color(0xFF003826),
        primaryContainer = Color(0xFF244A3A),
        onPrimaryContainer = Color(0xFFD2ECDD),
        secondaryContainer = Color(0xFF2D4438),
        onSecondaryContainer = Color(0xFFD4E9DA),
        tertiary = Color(0xFFD7B9F7),
        tertiaryContainer = Color(0xFF45315C),
        onTertiaryContainer = Color(0xFFF0E1FF),
        background = Color(0xFF111914),
        onBackground = Color(0xFFE6EFE7),
        surface = Color(0xFF18221B),
        onSurface = Color(0xFFE6EFE7),
        surfaceContainer = Color(0xFF202B23),
        surfaceContainerLow = Color(0xFF1A241D),
        surfaceContainerHigh = Color(0xFF27342B),
        surfaceContainerHighest = Color(0xFF324036),
        onSurfaceVariant = Color(0xFFBCCDC0),
        outlineVariant = Color(0xFF3E4E43),
    )

private class BikeData(private val context: android.content.Context) {
    val catalog = Catalog.load(context.assets)
    val stationOverview = StationOverview(catalog.stations)
    val map = CityMap.open(context)
    val railway by lazy { RailNetwork(context.assets) }
    val planner by lazy {
        JourneyPlanner(
            catalog,
            Planner(catalog, RoadNetwork.load(context)),
            WalkNetwork.load(context),
        )
    }

    companion object {
        private var loaded: BikeData? = null

        @Synchronized
        fun load(context: android.content.Context): BikeData =
            loaded ?: BikeData(context.applicationContext).also { loaded = it }
    }
}

private sealed interface AppData {
    data object Loading : AppData

    data object Failed : AppData

    data class Ready(val data: BikeData) : AppData
}

class MainActivity : ComponentActivity() {
    private var shared by mutableStateOf<String?>(null)

    private fun acceptShare(input: android.content.Intent?) {
        if (input?.action == android.content.Intent.ACTION_SEND)
            shared =
                input
                    .getCharSequenceExtra(android.content.Intent.EXTRA_TEXT)
                    ?.toString()
                    ?.take(5000)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        acceptShare(intent)
    }

    override fun onResume() {
        super.onResume()
        HomePerformance.attach(window)
    }

    override fun onPause() {
        HomePerformance.detach(window)
        super.onPause()
    }

    @Suppress("DEPRECATION")
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        HomePerformance.windowReady(window)
        val panel = window.decorView.display ?: return
        val active = panel.mode
        val fast =
            panel.supportedModes
                .filter {
                    it.physicalWidth == active.physicalWidth &&
                        it.physicalHeight == active.physicalHeight
                }
                .maxByOrNull { it.refreshRate } ?: return
        val params = window.attributes
        params.preferredRefreshRate = fast.refreshRate
        if (android.os.Build.VERSION.SDK_INT < 35) params.preferredDisplayModeId = fast.modeId
        window.attributes = params
        if (android.os.Build.VERSION.SDK_INT >= 35)
            window.decorView.requestedFrameRate =
                android.view.View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) acceptShare(intent)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light) {
                val app by
                    produceState<AppData>(AppData.Loading, assets) {
                        value =
                            withContext(Dispatchers.IO) {
                                try {
                                    AppData.Ready(BikeData.load(applicationContext))
                                } catch (error: Exception) {
                                    android.util.Log.e(
                                        "HangHaiBike",
                                        "Could not load the offline map",
                                        error,
                                    )
                                    AppData.Failed
                                }
                            }
                    }
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    when (val loaded = app) {
                        AppData.Loading -> LoadScreen(false)
                        AppData.Failed -> LoadScreen(true)
                        is AppData.Ready -> BikeHome(loaded.data, shared) { shared = null }
                    }
                }
            }
        }
    }
}

@Composable
private fun LoadScreen(failed: Boolean) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BikeSymbol(Modifier.size(56.dp), MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        Text("杭海骑行", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(14.dp))
        if (!failed) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
        Spacer(Modifier.height(12.dp))
        Text(
            if (failed) "离线数据读取失败，请重新安装完整安装包" else "正在载入离线地图",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal enum class Endpoint(val label: String, val mark: String, val tint: Color) {
    Origin("起点", "起", Color(0xFF0068C9)),
    Destination("终点", "终", Color(0xFFC12D41)),
}

private val PlaceSaver =
    androidx.compose.runtime.saveable.listSaver<Place, Any>(
        save = { listOf(it.point.lon, it.point.lat, it.name, it.stationId.orEmpty()) },
        restore = {
            Place(
                GeoPoint(it[0] as Double, it[1] as Double),
                it[2] as String,
                (it[3] as String).ifEmpty { null },
            )
        },
    )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BikeHome(data: BikeData, shared: String?, consumed: () -> Unit) {
    var origin by
        rememberSaveable(stateSaver = PlaceSaver) {
            mutableStateOf(Place(GeoPoint(120.2950, 30.4244), "保健路附近"))
        }
    var destination by
        rememberSaveable(stateSaver = PlaceSaver) {
            mutableStateOf(Place(GeoPoint(120.3880, 30.4428), "海宁高铁西站附近"))
        }
    val context = androidx.compose.ui.platform.LocalContext.current
    val settings = remember(context) { RentalSettings(context) }
    var rentalTiming by remember(settings) { mutableStateOf(settings.read()) }
    var editingTiming by rememberSaveable { mutableStateOf(false) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var openAfterPlanning by remember { mutableStateOf(false) }
    var selectedFare by rememberSaveable(origin, destination) { mutableStateOf(0) }
    val plans =
        remember(origin, destination, rentalTiming) {
            androidx.compose.runtime.mutableStateMapOf<Int, Journey>()
        }
    var ranked by
        remember(origin, destination, rentalTiming) {
            mutableStateOf(emptyMap<RoutePriority, Journey>())
        }
    var priority by rememberSaveable(origin, destination) { mutableStateOf<RoutePriority?>(null) }
    val plan =
        when {
            !requested -> null
            priority == RoutePriority.Cheapest -> ranked[RoutePriority.Cheapest] ?: plans[0]
            priority != null -> ranked[priority]
            else -> plans[selectedFare]
        }
    var retry by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val failedFares =
        remember(origin, destination, rentalTiming) {
            androidx.compose.runtime.mutableStateMapOf<Int, String>()
        }
    var loadError by remember(origin, destination, rentalTiming) { mutableStateOf<String?>(null) }
    val error = loadError ?: if (requested) failedFares[selectedFare] else null
    val working = requested && plan == null && error == null
    var prices by remember(origin, destination) { mutableStateOf(listOf(0)) }
    var importText by rememberSaveable { mutableStateOf("") }
    var sharedPending by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(shared) {
        if (shared != null) {
            sharedPending = shared
            consumed()
        }
    }
    var choosing by rememberSaveable { mutableStateOf<Endpoint?>(null) }
    var picking by rememberSaveable { mutableStateOf<Endpoint?>(null) }
    var showingSources by remember { mutableStateOf(false) }
    var showingPerformance by rememberSaveable { mutableStateOf(false) }
    var tapped by remember { mutableStateOf<GeoPoint?>(null) }
    var peek by remember { mutableStateOf<Place?>(null) }
    var launchError by remember { mutableStateOf<String?>(null) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val scroll = rememberScrollState()

    if (HomePerformance.recording) {
        val scrolling = scroll.isScrollInProgress
        androidx.compose.runtime.DisposableEffect(scrolling) {
            val timeline = HomePerformance.timeline
            val slot = if (scrolling) timeline?.begin(HomeWork.Scroll) else null
            onDispose { if (slot != null) timeline?.end(slot) }
        }
    }

    fun openNavigation(leg: JourneyLeg) {
        picking = null
        HomePerformance.event("打开高德")
        launchError = openAmapRoute(context, leg)
    }

    fun update(endpoint: Endpoint, place: Place) {
        HomePerformance.event("更改行程端点")
        if (endpoint == Endpoint.Origin) origin = place else destination = place
        requested = false
        importText = ""
        choosing = null
        picking = null
        peek = null
        openAfterPlanning = false
        launchError = null
    }
    LaunchedEffect(tapped) {
        val point = tapped ?: return@LaunchedEffect
        val name = withContext(Dispatchers.IO) { data.map.nameAt(point) }
        val place =
            Place(
                point,
                name ?: String.format(Locale.ROOT, "地图选点 %.5f, %.5f", point.lat, point.lon),
            )
        val endpoint = picking
        if (endpoint == null) peek = place else update(endpoint, place)
        tapped = null
    }
    LaunchedEffect(picking) { if (picking != null) scroll.animateScrollTo(0) }
    fun selectFare(amount: Int, source: RoutePriority? = null) {
        HomePerformance.event("选择方案")
        selectedFare = amount
        priority = source
        openAfterPlanning = false
        launchError = null
        requested = true
        if (loadError != null || amount in failedFares) retry++
    }

    LaunchedEffect(origin, destination, rentalTiming, retry) {
        val start = origin
        val end = destination
        loadError = null
        failedFares.clear()
        try {
            val fares =
                withContext(Dispatchers.Default) {
                    measureHome(HomeWork.Fares) { data.railway.tripFares(start, end) }
                }
            prices = fares
            val base =
                plans[0]
                    ?: kotlinx.coroutines
                        .runInterruptible(Dispatchers.Default) {
                            measureHome(HomeWork.Cycling) {
                                data.planner.plan(start, end, rentalTiming)
                            }
                        }
                        .also { plans[0] = it }
            val planner = data.railway.FarePlanner(base, data.planner, data.catalog, fares)
            val pending = fares.filterNot(plans::containsKey).toMutableList()
            while (pending.isNotEmpty()) {
                val amount = selectedFare.takeIf { it in pending } ?: pending.last()
                pending.remove(amount)
                try {
                    plans[amount] =
                        kotlinx.coroutines.runInterruptible(Dispatchers.Default) {
                            measureHome(HomeWork.Railway) { planner.plan(amount) }
                        }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: IllegalStateException) {
                    failedFares[amount] = e.message ?: "这一档路线暂时无法计算，请重试"
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = "离线路线读取失败，点规划按钮可重试"
        }
        ranked = recommendations(plans.values)
        priority?.let { ranked[it] }?.let { selectedFare = it.fare }
    }
    LaunchedEffect(plan, openAfterPlanning, error) {
        if (!openAfterPlanning) return@LaunchedEffect
        if (error != null) {
            openAfterPlanning = false
            return@LaunchedEffect
        }
        val result = plan ?: return@LaunchedEffect
        openAfterPlanning = false
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
            result.primaryNavigationLeg?.let(::openNavigation)
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter,
    ) {
        val mapHeight =
            if (picking != null) maxHeight * .50f else (maxHeight * .31f).coerceIn(160.dp, 250.dp)
        Column(Modifier.widthIn(max = 650.dp).fillMaxSize().padding(horizontal = 15.dp)) {
            HomeHeader { showingSources = true }
            PerformanceControls(showingPerformance) { showingPerformance = it }
            Column(
                Modifier.weight(1f).verticalScroll(scroll).padding(bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RouteMap(
                    data.map,
                    data.stationOverview,
                    origin,
                    destination,
                    plan,
                    { tapped = it },
                    { station ->
                        val place = station.asPlace()
                        val endpoint = picking
                        if (endpoint == null) peek = place else update(endpoint, place)
                    },
                    Modifier.fillMaxWidth().height(mapHeight),
                    picking?.label,
                )
                if (picking != null) TextButton(onClick = { picking = null }) { Text("取消地图选点") }
                TripPicker(
                    origin,
                    destination,
                    working,
                    onSelect = {
                        picking = null
                        openAfterPlanning = false
                        importText = ""
                        choosing = it
                    },
                    onSwap = {
                        val old = origin
                        origin = destination
                        destination = old
                        requested = false
                        openAfterPlanning = false
                        launchError = null
                    },
                    onPlan = {
                        val current = plan
                        if (current == null) {
                            selectFare(selectedFare)
                            openAfterPlanning = selectedFare == 0
                        } else {
                            current.primaryNavigationLeg?.let(::openNavigation)
                        }
                    },
                    prices = prices,
                    selectedFare = selectedFare,
                    onFare = { selectFare(it) },
                    rentalTiming = rentalTiming,
                    editTiming = { editingTiming = true },
                    baseline = plans[0],
                    journey = plan,
                )
                if (picking == null)
                    RecommendedRoutes(ranked, plans[0], priority, error = loadError) { kind, route
                        ->
                        selectFare(route.fare, kind)
                    }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                plan?.let { result -> RouteCard(result, ::openNavigation) }
            }
        }
    }
    if (editingTiming) {
        RentalSettingsDialog(rentalTiming, dismiss = { editingTiming = false }) { timing ->
            if (timing != rentalTiming) {
                settings.save(timing)
                openAfterPlanning = false
                rentalTiming = timing
            }
            editingTiming = false
        }
    }
    sharedPending?.let { incoming ->
        fun pick(endpoint: Endpoint) {
            importText = incoming
            choosing = endpoint
            sharedPending = null
        }
        AlertDialog(
            onDismissRequest = { sharedPending = null },
            title = { Text("使用分享的地点") },
            text = { Text(incoming.take(160), maxLines = 3, overflow = TextOverflow.Ellipsis) },
            confirmButton = {
                TextButton(onClick = { pick(Endpoint.Destination) }) { Text("选作终点") }
            },
            dismissButton = { TextButton(onClick = { pick(Endpoint.Origin) }) { Text("选作起点") } },
        )
    }
    launchError?.let { message ->
        AlertDialog(
            onDismissRequest = { launchError = null },
            title = { Text("未能打开高德地图") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { launchError = null }) { Text("返回路线") } },
        )
    }
    choosing?.let { which ->
        PlacePicker(
            data.map,
            importText,
            which,
            if (which == Endpoint.Origin) origin else destination,
            { choosing = null },
            {
                choosing = null
                picking = which
            },
            { update(which, it) },
        )
    }
    if (showingSources)
        SourcesSheet(
            data.catalog,
            {
                showingSources = false
                showingPerformance = true
            },
        ) {
            showingSources = false
        }
    peek?.let { place ->
        AlertDialog(
            onDismissRequest = { peek = null },
            title = { Text(place.name) },
            text = {
                val station = place.stationId?.let(data.catalog.byId::get)
                if (station != null)
                    Text(
                        listOfNotNull(
                                station.city,
                                station.number,
                                station.address.takeIf(String::isNotBlank),
                            )
                            .joinToString(" · ")
                    )
            },
            confirmButton = {
                TextButton(onClick = { update(Endpoint.Destination, place) }) { Text("设为终点") }
            },
            dismissButton = {
                TextButton(onClick = { update(Endpoint.Origin, place) }) { Text("设为起点") }
            },
        )
    }
}

@Composable
private fun HomeHeader(info: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            Modifier.size(46.dp),
            shape = RoundedCornerShape(16.dp),
            color = colors.primaryContainer,
        ) {
            Box(contentAlignment = Alignment.Center) {
                BikeSymbol(Modifier.size(31.dp), colors.onPrimaryContainer)
            }
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "杭海骑行",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.6).sp,
                lineHeight = 31.sp,
            )
            Text(
                "公共自行车路线",
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
            )
        }
        FilledTonalIconButton(onClick = info, modifier = Modifier.size(44.dp)) {
            Icon(
                Icons.Default.Info,
                contentDescription = "数据来源和使用说明",
                modifier = Modifier.size(21.dp),
            )
        }
    }
}

@Composable
private fun RecommendedRoutes(
    ranked: Map<RoutePriority, Journey>,
    base: Journey?,
    selected: RoutePriority?,
    error: String?,
    select: (RoutePriority, Journey) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val routes =
        RoutePriority.entries.map { kind ->
            ranked[kind] ?: base?.takeIf { kind == RoutePriority.Cheapest }
        }
    val waiting = if (error == null) "计算中…" else "暂不可用"
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = colors.surface) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
            Row(
                Modifier.fillMaxWidth().selectableGroup(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "方案对比",
                    Modifier.weight(.83f),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
                RoutePriority.entries.forEachIndexed { index, kind ->
                    val route = routes[index]
                    val active = selected == kind
                    Box(
                        Modifier.weight(1f)
                            .padding(horizontal = 2.dp)
                            .background(
                                if (active) colors.primary else colors.surfaceContainerHigh,
                                RoundedCornerShape(12.dp),
                            )
                            .selectable(
                                selected = active,
                                enabled = route != null,
                                role = Role.Tab,
                                onClick = { route?.let { select(kind, it) } },
                            )
                            .heightIn(min = 46.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            kind.title,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            color = if (active) colors.onPrimary else colors.onSurface,
                        )
                    }
                }
            }
            ComparisonRow("全程用时", routes, missing = waiting) {
                (if (it.hasEstimates) "粗估 " else "约 ") + "${it.minutes} 分钟"
            }
            ComparisonRow("轨道票价", routes) { "${it.fare} 元" }
            ComparisonRow("全程距离", routes) { formatDistance(it.metres) }
            ComparisonRow("步行距离", routes) { formatDistance(it.walkMetres) }
            ComparisonRow("骑行距离", routes) { trip ->
                formatDistance(
                    trip.legs.sumOf { if (it.mode == TravelMode.Ride) it.path.metres else 0.0 }
                )
            }
            ComparisonRow("乘坐轨道", routes) { trip ->
                "${trip.legs.sumOf { it.train?.stops ?: 0 }} 站"
            }
            ComparisonRow("还车点", routes) { trip ->
                if (trip.legs.any { it.mode == TravelMode.Ride }) trip.returnStation.displayName
                else "—"
            }
            val same =
                ranked.keys.groupBy { ranked.getValue(it).fare }.values.firstOrNull { it.size > 1 }
            if (same != null)
                Text(
                    same.joinToString("、") { it.title } + "对应同一路线",
                    modifier = Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
        }
    }
}

@Composable
private fun ComparisonRow(
    label: String,
    routes: List<Journey?>,
    missing: String = "—",
    value: (Journey) -> String,
) {
    val colors = MaterialTheme.colorScheme
    HorizontalDivider(Modifier.padding(vertical = 1.dp), color = colors.outlineVariant)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.weight(.83f),
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
        )
        routes.forEachIndexed { index, route ->
            val cell = route?.let(value) ?: missing
            Text(
                cell,
                modifier =
                    Modifier.weight(1f).padding(horizontal = 2.dp).clearAndSetSemantics {
                        contentDescription = "${RoutePriority.entries[index].title}，$label，$cell"
                    },
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun TripPicker(
    origin: Place,
    destination: Place,
    working: Boolean,
    onSelect: (Endpoint) -> Unit,
    onSwap: () -> Unit,
    onPlan: () -> Unit,
    prices: List<Int>,
    selectedFare: Int,
    onFare: (Int) -> Unit,
    rentalTiming: RentalTiming,
    editTiming: () -> Unit,
    baseline: Journey?,
    journey: Journey?,
) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(28.dp), color = colors.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "规划骑行",
                    Modifier.weight(1f).padding(start = 3.dp),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                TextButton(onClick = editTiming) {
                    Text("换车上限 ${rentalTiming.rideLimitMinutes} 分钟")
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    EndpointRow(Endpoint.Origin, origin) { onSelect(Endpoint.Origin) }
                    EndpointRow(Endpoint.Destination, destination) {
                        onSelect(Endpoint.Destination)
                    }
                }
                FilledTonalIconButton(
                    onClick = onSwap,
                    enabled = !working,
                    modifier = Modifier.size(44.dp).semantics { contentDescription = "交换起点和终点" },
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text("⇅", fontSize = 23.sp, fontWeight = FontWeight.Medium)
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "轨道票价",
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
            )
            val tabScroll =
                rememberSaveable(origin, destination, saver = ScrollState.Saver) { ScrollState(0) }
            FareTabs(prices, selectedFare, tabScroll, onFare)
            if (journey != null) {
                val modes =
                    if (journey.fare == 0) "不坐轨道"
                    else "乘轨道 ${journey.legs.sumOf { it.train?.stops ?: 0 }} 站"
                val duration =
                    if (journey.hasEstimates) "全程粗估 ${journey.minutes} 分钟"
                    else "全程约 ${journey.minutes} 分钟"
                val difference =
                    if (
                        journey.fare > 0 &&
                            baseline != null &&
                            !baseline.hasEstimates &&
                            !journey.hasEstimates
                    ) {
                        val delta = baseline.minutes - journey.minutes
                        when {
                            delta > 0 -> " · 比 0 元省 ${delta} 分钟"
                            delta < 0 -> " · 比 0 元多 ${-delta} 分钟"
                            else -> " · 与 0 元用时相当"
                        }
                    } else ""
                Text(
                    "$modes · $duration$difference",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(bottom = 7.dp),
                )
            }
            val navigationMode = journey?.primaryNavigationLeg?.mode?.amapMode
            Button(
                onClick = onPlan,
                enabled = !working && (journey == null || navigationMode != null),
                modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
                shape = RoundedCornerShape(17.dp),
            ) {
                if (working) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    when {
                        working -> "正在规划路线"
                        navigationMode != null -> "打开首段高德${navigationMode.label}"
                        journey != null -> "查看下方路线"
                        selectedFare > 0 -> "规划轨道接驳"
                        else -> "规划并打开高德"
                    },
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun FareTabs(
    prices: List<Int>,
    selected: Int,
    scroll: ScrollState,
    onSelect: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainer,
    ) {
        val density = LocalDensity.current
        var viewportWidth by remember { androidx.compose.runtime.mutableIntStateOf(0) }
        val minWidth = with(density) { 34.sp.toDp() + 12.dp }.coerceAtLeast(48.dp)
        val width = (with(density) { viewportWidth.toDp() } / prices.size).coerceAtLeast(minWidth)
        LaunchedEffect(selected, viewportWidth, prices) {
            val index = prices.indexOf(selected)
            if (index < 0 || viewportWidth == 0) return@LaunchedEffect
            val itemWidth = with(density) { width.roundToPx() }
            val left = index * itemWidth
            val target =
                scroll.value.coerceIn((left + itemWidth - viewportWidth).coerceAtMost(left), left)
            if (target != scroll.value) scroll.scrollTo(target.coerceAtLeast(0))
        }
        Row(
            Modifier.fillMaxWidth()
                .padding(3.dp)
                .onSizeChanged { viewportWidth = it.width }
                .horizontalScroll(scroll)
                .selectableGroup()
        ) {
            for (fare in prices) {
                val active = fare == selected
                Box(
                    Modifier.width(width)
                        .heightIn(min = 44.dp)
                        .then(
                            if (active)
                                Modifier.background(colors.primary, RoundedCornerShape(11.dp))
                            else Modifier
                        )
                        .selectable(
                            selected = active,
                            role = Role.Tab,
                            onClick = { onSelect(fare) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "${fare} 元",
                        maxLines = 1,
                        softWrap = false,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (active) colors.onPrimary else colors.onSurfaceVariant,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun EndpointRow(endpoint: Endpoint, station: Place, clicked: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = clicked,
        shape =
            if (endpoint == Endpoint.Origin) RoundedCornerShape(16.dp, 16.dp, 6.dp, 6.dp)
            else RoundedCornerShape(6.dp, 6.dp, 16.dp, 16.dp),
        color = colors.surfaceContainer,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "选择${endpoint.label}" },
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(Modifier.size(29.dp), shape = CircleShape, color = endpoint.tint) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        endpoint.mark,
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    endpoint.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
                Text(
                    station.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun RouteCard(plan: Journey, openNavigation: (JourneyLeg) -> Unit) {
    val dark = isSystemInDarkTheme()
    val overviewBackground = if (dark) Color(0xFF29495E) else Color(0xFFD2E7F5)
    val overviewText = if (dark) Color(0xFFF1F7FB) else Color(0xFF19364A)
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth()) {
            Surface(color = overviewBackground, contentColor = overviewText) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val title =
                        when {
                            plan.fare > 0 -> "轨道接驳 · ${plan.fare} 元"
                            plan.legs.any { it.mode == TravelMode.Transfer } -> "跨城换骑"
                            plan.legs.none { it.mode == TravelMode.Ride } -> "全程步行"
                            else -> "同城骑行"
                        }
                    Text(
                        when {
                            plan.legs.isEmpty() -> "起终点重合"
                            plan.hasEstimates -> "$title · 粗估 ${plan.minutes} 分钟"
                            else -> "$title · 约 ${plan.minutes} 分钟"
                        },
                        style = MaterialTheme.typography.titleLarge,
                    )
                    if (plan.fare == 0 || plan.legs.any { it.mode == TravelMode.Ride }) {
                        Text(
                            "还车点 · ${plan.returnStation.displayName}",
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            listOf(plan.returnStation.city, plan.returnStation.address)
                                .filter(String::isNotBlank)
                                .joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (plan.fare > 0) Text("普通成人单程票 · 含约 7 分钟进出站及候车，每次换乘另计约 4 分钟。")
                    if (plan.hasEstimates) Text("部分接驳仅有直线距离，全程用时为粗估。")
                    else if (plan.fare > 0)
                        Text(
                            "接驳步行约 ${plan.walkMetres.toInt()} 米 · 骑行 ${formatDistance(plan.legs.filter { it.mode == TravelMode.Ride }.sumOf { it.path.metres })}"
                        )
                    else if (plan.legs.isNotEmpty())
                        Text(
                            "全程 ${formatDistance(plan.metres)} · 其中步行约 ${plan.walkMetres.toInt()} 米"
                        )
                }
            }
            if (plan.legs.isNotEmpty())
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for ((index, leg) in plan.legs.withIndex()) {
                        if (index > 0) HorizontalDivider()
                        Text(leg.title(), style = MaterialTheme.typography.titleMedium)
                        val distance = formatDistance(leg.path.metres)
                        val distanceLabel = if (leg.path.straightLine) "直线 $distance" else distance
                        Text(
                            if (leg.train != null)
                                "${leg.from.name}上车 → ${leg.to.name} · 往${leg.train.direction}方向"
                            else "${leg.from.name} → ${leg.to.name} · $distanceLabel",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (leg.mode == TravelMode.Ride) {
                            if (!leg.path.straightLine)
                                Text(
                                    "预计骑行 ${kotlin.math.ceil(leg.path.metres / BIKE_METRES_PER_MINUTE).toInt()} 分钟"
                                )
                            if (leg.renewAfter) Text("在此先完成还车，再借车开始下一段。")
                            if (leg.path.needsRenewal(plan.rentalTiming))
                                Text(
                                    "本段预计超过设定的 ${plan.rentalTiming.rideLimitMinutes} 分钟，沿线未找到能在上限内到达的换车点。"
                                )
                        }
                        leg.mode.amapMode?.let { mode ->
                            OutlinedButton(onClick = { openNavigation(leg) }) {
                                Text("打开高德${mode.label}")
                            }
                        }
                    }
                }
        }
    }
}

internal fun formatDistance(metres: Double): String =
    if (metres >= 1000) String.format(Locale.ROOT, "%.1f 公里", metres / 1000)
    else "${metres.toInt()} 米"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlacePicker(
    store: CityMap,
    initialText: String,
    endpoint: Endpoint,
    current: Place,
    dismiss: () -> Unit,
    onMap: () -> Unit,
    select: (Place) -> Unit,
) {
    var query by rememberSaveable(endpoint, initialText) { mutableStateOf(initialText) }
    var rawGcj by rememberSaveable { mutableStateOf(true) }
    var parsed by remember { mutableStateOf<Place?>(null) }
    var importMessage by remember { mutableStateOf<String?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var city by rememberSaveable(endpoint) { mutableStateOf("全部") }
    val shops = remember(context) { ImportedShops(context) }
    val saved = remember(query, city) { if (city == "全部") shops.matches(query) else emptyList() }
    val link = remember(query) { mapShareLink(query) }
    val direct = remember(query, rawGcj) { parseMapPlace(query, rawGcj) }
    LaunchedEffect(query) {
        parsed = null
        importMessage = null
        if (link != null && direct == null) {
            importMessage = "正在读取高德分享地点…"
            parsed =
                kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                    try {
                        resolveMapShare(query)
                    } catch (_: java.io.IOException) {
                        null
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                }
            importMessage = if (parsed == null) "分享中未读到坐标，可粘贴经纬度或在地图上选点。" else null
        }
    }
    var results by remember { mutableStateOf(emptyList<MapPlace>()) }
    var busy by remember { mutableStateOf(true) }
    LaunchedEffect(store, query, city, current) {
        busy = true
        kotlinx.coroutines.delay(140)
        results =
            if (link != null || direct != null) emptyList()
            else
                withContext(Dispatchers.IO) {
                    measureHome(HomeWork.Search) { store.search(query, current.point, city) }
                }
        busy = false
    }
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().imePadding().padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("选择${endpoint.label}", style = MaterialTheme.typography.headlineSmall)
                TextButton(onClick = onMap) { Text("地图选点") }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it.take(5000) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("搜店名、地址，或粘贴高德分享、经纬度") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (item in listOf("全部", "杭州", "海宁")) FilterChip(
                    city == item,
                    { city = item },
                    { Text(item) },
                )
            }
            if (direct != null && link == null)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(rawGcj, { rawGcj = true }, { Text("高德坐标") })
                    FilterChip(!rawGcj, { rawGcj = false }, { Text("GPS 坐标") })
                }
            val imported = direct ?: parsed
            if (imported != null)
                Button(
                    onClick = {
                        shops.remember(imported)
                        select(imported)
                    }
                ) {
                    Text("使用" + imported.name)
                }
            importMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (query.isNotBlank() && link == null && direct == null)
                TextButton(
                    onClick = {
                        if (!searchAmap(context, query, current.point))
                            importMessage = "请安装高德地图，或使用下方离线结果。"
                    }
                ) {
                    Text("去高德搜「${query.take(18)}」")
                }
            if (link != null || imported != null) Spacer(Modifier.height(2.dp))
            else if (busy) Text("正在查找…", Modifier.padding(10.dp))
            else if (results.isEmpty() && saved.isEmpty())
                Text("本地未收录，可去高德搜店名，再分享给杭海骑行。", Modifier.padding(10.dp))
            else
                LazyColumn(Modifier.heightIn(max = 430.dp)) {
                    items(saved) { place ->
                        TextButton(onClick = { select(place) }) { Text("${place.name} · 已导入") }
                    }
                    items(results) { hit ->
                        Surface(
                            onClick = { select(hit.place) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(vertical = 9.dp, horizontal = 6.dp)) {
                                Text(hit.place.name, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    listOf(hit.city, hit.category, hit.address)
                                        .filter(String::isNotBlank)
                                        .joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourcesSheet(catalog: Catalog, performance: () -> Unit, close: () -> Unit) {
    ModalBottomSheet(onDismissRequest = close, shape = RoundedCornerShape(29.dp, 29.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            Text(
                "离线数据",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            OutlinedButton(onClick = performance) { Text("首页性能调试") }
            Text("本机缓存 ${catalog.stations.size} 个有效坐标点。杭州来自 2026 年 11 月公开底表，海宁来自 2023 年 7 月快照。")
            Text("部分站点已经叮达样本核对。站点坐标按跨城样本估算对齐，临近道路的接入段和停车区域需以现场为准。")
            Text(
                "离线地图与地名覆盖杭州市及海宁市行政边界，来源为 2026-11-01 的 OpenStreetMap 数据。步行距离含选点和站点接入道路的估算。跨城换借使用南大街南。"
            )
            Text(
                "轨道票价取自 2026-11-06 站间表快照（OpenMetro、杭州地铁查询、杭州日报转载的杭海城际票价图）。在临平南高铁站分段计价。线路来自 OpenStreetMap，时间为静态估算。"
            )
            Text(
                "骑行道路和地图 © OpenStreetMap contributors · ODbL 1.0\nopenstreetmap.org/copyright",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun BikeSymbol(modifier: Modifier, tint: Color, stroke: Dp = 1.7.dp) {
    Canvas(modifier) {
        val scale = size.width / 36
        fun p(x: Int, y: Int) = Offset(x * scale, y * scale)
        val width = stroke.toPx()
        drawCircle(tint, 5.5f * scale, p(8, 24), style = Stroke(width))
        drawCircle(tint, 5.5f * scale, p(28, 24), style = Stroke(width))
        listOf(
                p(8, 24) to p(15, 13),
                p(15, 13) to p(21, 24),
                p(8, 24) to p(21, 24),
                p(21, 24) to p(25, 11),
                p(25, 11) to p(28, 24),
                p(24, 11) to p(29, 11),
                p(12, 13) to p(17, 13),
            )
            .forEach { (start, end) -> drawLine(tint, start, end, width, StrokeCap.Round) }
    }
}
