package cn.hanghai.bike

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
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
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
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
        @Volatile
        var loaded: BikeData? = null
            private set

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
                var loadAttempt by remember { mutableIntStateOf(0) }
                val app by
                    produceState<AppData>(
                        BikeData.loaded?.let { AppData.Ready(it) } ?: AppData.Loading,
                        assets,
                        loadAttempt,
                    ) {
                        if (value == AppData.Failed) value = AppData.Loading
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
                        AppData.Loading -> LoadScreen()
                        AppData.Failed -> LoadScreen { loadAttempt++ }
                        is AppData.Ready -> BikeHome(loaded.data, shared) { shared = null }
                    }
                }
            }
        }
    }
}

@Composable
private fun LoadScreen(onRetry: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BikeSymbol(Modifier.size(56.dp), MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        Text("杭海骑行", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(14.dp))
        if (onRetry == null) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
        Spacer(Modifier.height(12.dp))
        Text(
            if (onRetry != null) "离线数据读取失败，请重新安装完整安装包" else "正在载入离线地图",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (onRetry != null) Button(onClick = onRetry) { Text("重新加载") }
    }
}

internal enum class Endpoint(val label: String, val mark: String, val tint: Color) {
    Origin("起点", "起", Color(0xFF0068C9)),
    Destination("终点", "终", Color(0xFFC12D41)),
}

internal val PlaceSaver =
    androidx.compose.runtime.saveable.listSaver<Place?, Any>(
        save = { p ->
            p?.let { listOf(it.point.lon, it.point.lat, it.name, it.stationId.orEmpty()) }.orEmpty()
        },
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
    var selectedOrigin by rememberSaveable(stateSaver = PlaceSaver) { mutableStateOf<Place?>(null) }
    var destination by rememberSaveable(stateSaver = PlaceSaver) { mutableStateOf<Place?>(null) }
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    LaunchedEffect(data) {
        try {
            coroutineScope {
                listOf("network.bin", "streets.walkmap")
                    .map { name ->
                        async(Dispatchers.IO) { runInterruptible { cachedAsset(appContext, name) } }
                    }
                    .awaitAll()
            }
        } catch (e: java.io.IOException) {
            android.util.Log.w("HangHaiBike", "Could not prepare route data in advance", e)
        }
    }
    val location = rememberHomeLocation()
    val origin = selectedOrigin ?: location?.let { Place(it, "当前位置") }
    val ready = origin != null && destination != null
    val context = androidx.compose.ui.platform.LocalContext.current
    val settings = remember(context) { RentalSettings(context) }
    var rentalTiming by remember(settings) { mutableStateOf(settings.read()) }
    var editingTiming by rememberSaveable { mutableStateOf(false) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var selectedFare by rememberSaveable(origin, destination) { mutableStateOf(0) }
    val plans =
        remember(origin, destination, rentalTiming) {
            androidx.compose.runtime.mutableStateMapOf<Int, Journey>()
        }
    var sort by rememberSaveable { mutableStateOf(RouteSort.Time) }
    var comparisonExpanded by rememberSaveable { mutableStateOf(false) }
    val plan = if (requested) plans[selectedFare] else null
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
    var importingTrip by rememberSaveable { mutableStateOf(false) }
    var tripText by rememberSaveable { mutableStateOf("") }
    var choosing by rememberSaveable { mutableStateOf<Endpoint?>(null) }
    var picking by rememberSaveable { mutableStateOf<Endpoint?>(null) }
    LaunchedEffect(shared) {
        if (shared != null) {
            if (choosing != null) {
                importText = shared
            } else {
                tripText = shared
                importingTrip = true
                choosing = null
            }
            picking = null
            consumed()
        }
    }
    var showingSources by remember { mutableStateOf(false) }
    var showingPerformance by rememberSaveable { mutableStateOf(false) }
    var tapped by remember { mutableStateOf<GeoPoint?>(null) }
    var peek by remember { mutableStateOf<Place?>(null) }
    var launchError by remember { mutableStateOf<String?>(null) }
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
        if (endpoint == Endpoint.Origin) selectedOrigin = place else destination = place
        requested = false
        importText = ""
        choosing = null
        picking = null
        peek = null
        launchError = null
    }
    val onMapPick: (GeoPoint) -> Unit = remember { { point -> tapped = point } }
    val onMapStation: (Station) -> Unit = remember {
        { station ->
            val place = station.asPlace()
            val endpoint = picking
            if (endpoint == null) peek = place else update(endpoint, place)
        }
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
    fun selectFare(amount: Int) {
        if (!ready) return
        selectedOrigin = origin
        HomePerformance.event("选择方案")
        selectedFare = amount
        launchError = null
        requested = true
        if (loadError != null || amount in failedFares) retry++
    }

    LaunchedEffect(requested, origin, destination, rentalTiming, retry) {
        if (!requested) return@LaunchedEffect
        val start = origin ?: return@LaunchedEffect
        val end = destination ?: return@LaunchedEffect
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
            suspend fun planFare(amount: Int) {
                try {
                    val journey =
                        runInterruptible(Dispatchers.Default) {
                            measureHome(HomeWork.Railway) { planner.plan(amount) }
                        }
                    plans[amount] = journey
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: IllegalStateException) {
                    failedFares[amount] = e.message ?: "这一档路线暂时无法计算，请重试"
                }
            }
            val preferred = selectedFare
            if (pending.remove(preferred)) planFare(preferred)
            coroutineScope {
                // Workers claim fares and publish results on Main. Only the search runs on Default.
                repeat(minOf(pending.size, 4, Runtime.getRuntime().availableProcessors())) {
                    launch {
                        while (pending.isNotEmpty()) {
                            val selected = selectedFare
                            val amount =
                                if (pending.remove(selected)) selected
                                else pending.removeAt(pending.lastIndex)
                            planFare(amount)
                        }
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = if (e is NoOutdoorRoute) e.message else "离线路线读取失败，点规划按钮可重试"
        }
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
                    onMapPick,
                    onMapStation,
                    Modifier.fillMaxWidth().height(mapHeight),
                    picking?.label,
                    location,
                )
                if (picking != null) TextButton(onClick = { picking = null }) { Text("取消地图选点") }
                TripPicker(
                    origin,
                    destination,
                    working,
                    onSelect = {
                        picking = null
                        importText = ""
                        choosing = it
                    },
                    onImport = { launch ->
                        picking = null
                        if (launch) {
                            importText = ""
                            choosing = Endpoint.Destination
                            if (!openAmapPicker(context))
                                android.widget.Toast.makeText(
                                        context,
                                        "未找到高德地图，可粘贴已有分享或直接搜索终点。",
                                        android.widget.Toast.LENGTH_LONG,
                                    )
                                    .show()
                        } else {
                            tripText = ""
                            importingTrip = true
                        }
                    },
                    onSwap = {
                        val old = origin
                        selectedOrigin = destination
                        destination = old
                        requested = false
                        launchError = null
                    },
                    onPlan = {
                        selectFare(selectedFare)
                        comparisonExpanded = true
                    },
                    rentalTiming = rentalTiming,
                    editTiming = { editingTiming = true },
                    planned = plan != null,
                )
                if (picking == null && ready) {
                    RouteComparison(
                        plans = plans.toMap(),
                        sort = sort,
                        expanded = comparisonExpanded,
                        selectedFare = plan?.fare,
                        pending =
                            requested &&
                                loadError == null &&
                                plans.size + failedFares.size < prices.size,
                        onToggle = {
                            comparisonExpanded = !comparisonExpanded
                            if (comparisonExpanded && !requested) selectFare(0)
                        },
                        onSort = {
                            if (!requested) selectFare(0)
                            sort = it
                            comparisonExpanded = true
                        },
                        onSelect = ::selectFare,
                    )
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
                rentalTiming = timing
            }
            editingTiming = false
        }
    }
    if (importingTrip)
        AmapImportSheet(
            origin,
            destination,
            tripText,
            { tripText = it },
            { importingTrip = false },
        ) { start, end, planNow ->
            if (start != null && (start != origin || planNow)) update(Endpoint.Origin, start)
            if (planNow && start == null && selectedOrigin == null) selectedOrigin = origin
            if (end != null && end != destination) update(Endpoint.Destination, end)
            selectedFare = 0
            requested = planNow
            comparisonExpanded = planNow
            importingTrip = false
            tripText = ""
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
            (if (which == Endpoint.Origin) origin?.point else destination?.point)
                ?: location
                ?: origin?.point
                ?: destination?.point,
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
private fun TripPicker(
    origin: Place?,
    destination: Place?,
    working: Boolean,
    onSelect: (Endpoint) -> Unit,
    onSwap: () -> Unit,
    onImport: (Boolean) -> Unit,
    onPlan: () -> Unit,
    rentalTiming: RentalTiming,
    editTiming: () -> Unit,
    planned: Boolean,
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
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onImport(true) }, modifier = Modifier.weight(1f)) {
                    Text("去高德选终点")
                }
                OutlinedButton(onClick = { onImport(false) }, modifier = Modifier.weight(1f)) {
                    Text("粘贴高德分享")
                }
            }
            Spacer(Modifier.height(6.dp))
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
                    enabled = !working && origin != null && destination != null,
                    modifier = Modifier.size(44.dp).semantics { contentDescription = "交换起点和终点" },
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text("⇅", fontSize = 23.sp, fontWeight = FontWeight.Medium)
                }
            }
            if (!planned) {
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onPlan,
                    enabled = !working && origin != null && destination != null,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
                    shape = RoundedCornerShape(17.dp),
                ) {
                    if (working) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (working) "正在规划路线" else "规划路线", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun EndpointRow(endpoint: Endpoint, station: Place?, clicked: () -> Unit) {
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
                    station?.name ?: "请选择${endpoint.label}",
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
    around: GeoPoint?,
    dismiss: () -> Unit,
    onMap: () -> Unit,
    select: (Place) -> Unit,
) {
    var query by rememberSaveable(endpoint, initialText) { mutableStateOf(initialText) }
    var rawGcj by rememberSaveable { mutableStateOf(true) }
    var retryImport by remember { mutableIntStateOf(0) }
    var importMessage by remember { mutableStateOf<String?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var tab by rememberSaveable(endpoint, initialText) { mutableStateOf("全部") }
    val showSaved = tab == "已导入"
    val shops = remember(context) { ImportedShops(context) }
    val input = if (showSaved) "" else query
    val link = remember(input) { mapShareLink(input) }
    val direct = remember(input, rawGcj) { parseMapPlace(input, rawGcj) }
    val lookup = lookupAmapShare(input, retryImport)
    val parsed =
        when (val result = lookup.share) {
            is AmapShare.Pin -> result.place
            is AmapShare.Route -> if (endpoint == Endpoint.Origin) result.start else result.end
            null -> null
        }
    var pasteAsDestination by
        rememberSaveable(endpoint, initialText) { mutableStateOf<String?>(null) }
    val imported = if (link == null) direct else parsed
    LaunchedEffect(pasteAsDestination, imported) {
        if (endpoint == Endpoint.Destination && pasteAsDestination == query && imported != null) {
            pasteAsDestination = null
            shops.remember(imported)
            select(imported)
        }
    }
    var results by remember { mutableStateOf(emptyList<MapPlace>()) }
    var busy by remember { mutableStateOf(true) }
    LaunchedEffect(store, query, tab, around) {
        if (showSaved) return@LaunchedEffect
        busy = true
        kotlinx.coroutines.delay(140)
        results =
            if (link != null || direct != null) emptyList()
            else
                withContext(Dispatchers.IO) {
                    measureHome(HomeWork.Search) { store.search(query, around, tab) }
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
            if (!showSaved && endpoint == Endpoint.Destination) {
                Text("在高德的地点详情点「分享 → 复制链接」，回来后粘贴为终点。", style = MaterialTheme.typography.bodySmall)
                Button(
                    onClick = {
                        val clipboard = readSharedClipboard(context)
                        if (clipboard.isNullOrBlank()) importMessage = "剪贴板没有分享链接，可在下方长按粘贴。"
                        else {
                            query = clipboard
                            pasteAsDestination = clipboard
                            importMessage =
                                if (
                                    mapShareLink(clipboard) == null &&
                                        parseMapPlace(clipboard) == null
                                )
                                    "请复制高德地点的分享链接。"
                                else null
                            retryImport++
                        }
                    }
                ) {
                    Text("粘贴为终点")
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = {
                    pasteAsDestination = null
                    importMessage = null
                    query = it.take(5000)
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(if (showSaved) "搜索已导入的地址" else "搜店名、地址，或粘贴高德分享、经纬度") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (item in listOf("全部", "杭州", "海宁", "已导入")) FilterChip(
                    tab == item,
                    {
                        pasteAsDestination = null
                        tab = item
                    },
                    { Text(item) },
                )
            }
            if (showSaved) {
                ImportedPlaceList(shops, query, select)
                Spacer(Modifier.height(10.dp))
                return@Column
            }
            if (direct != null && link == null)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(rawGcj, { rawGcj = true }, { Text("高德坐标") })
                    FilterChip(!rawGcj, { rawGcj = false }, { Text("GPS 坐标") })
                }
            if (imported != null)
                Button(
                    onClick = {
                        shops.remember(imported)
                        select(imported)
                    }
                ) {
                    Text("使用" + imported.name)
                }
            (if (link != null) lookup.message else importMessage)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
                if (link != null && it != "正在读取高德分享…")
                    TextButton(onClick = { retryImport++ }) { Text("重新读取") }
            }
            if (lookup.share is AmapShare.Route && parsed == null)
                Text("分享中没有可定位的${endpoint.label}，请单独复制这个地点。")
            if (query.isNotBlank() && link == null && direct == null)
                TextButton(
                    onClick = {
                        if (!searchAmap(context, query, around))
                            importMessage = "请安装高德地图，或使用下方离线结果。"
                    }
                ) {
                    Text("去高德搜「${query.take(18)}」")
                }
            if (link != null || imported != null) Spacer(Modifier.height(2.dp))
            else if (busy) Text("正在查找…", Modifier.padding(10.dp))
            else if (query.isBlank() && results.isEmpty()) Spacer(Modifier.height(2.dp))
            else if (results.isEmpty()) Text("本地未收录，可去高德搜店名，再分享给杭海骑行。", Modifier.padding(10.dp))
            else
                LazyColumn(Modifier.heightIn(max = 430.dp)) {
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

@Composable
private fun ImportedPlaceList(shops: ImportedShops, query: String, select: (Place) -> Unit) {
    var saved by remember(shops) { mutableStateOf(shops.all()) }
    val matches =
        remember(saved, query) {
            val key = searchKey(query)
            saved.filter { searchKey(it.name).contains(key) }
        }
    if (matches.isEmpty()) {
        Text(if (saved.isEmpty()) "还没有导入的地址" else "没有找到匹配的已导入地址", Modifier.padding(10.dp))
        return
    }
    LazyColumn(Modifier.heightIn(max = 430.dp)) {
        items(matches) { place ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Surface(onClick = { select(place) }, modifier = Modifier.weight(1f)) {
                    Column(Modifier.padding(vertical = 9.dp, horizontal = 6.dp)) {
                        Text(place.name, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            String.format(
                                Locale.ROOT,
                                "GPS %.5f, %.5f",
                                place.point.lon,
                                place.point.lat,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                TextButton(
                    onClick = { saved = shops.remove(place) },
                    modifier = Modifier.semantics { contentDescription = "删除${place.name}" },
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            }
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
