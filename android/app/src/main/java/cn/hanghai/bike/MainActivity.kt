package cn.hanghai.bike

import android.Manifest.permission.POST_NOTIFICATIONS
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.lifecycleScope
import java.util.Locale
import kotlinx.coroutines.Dispatchers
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
        lifecycleScope.launch { StationDataAccess.get(applicationContext).updates.check() }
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
        StationUpdateJob.schedule(this)
        val stationData = StationDataAccess.get(applicationContext)
        val tripSession = ViewModelProvider(this)[HomeTripSession::class.java]
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light) {
                var loadAttempt by remember { mutableIntStateOf(0) }
                val app by
                    produceState<AppData>(
                        stationData.home?.let { AppData.Ready(it) } ?: AppData.Loading,
                        assets,
                        loadAttempt,
                    ) {
                        if (value == AppData.Failed) value = AppData.Loading
                        value =
                            withContext(Dispatchers.IO) {
                                try {
                                    AppData.Ready(stationData.loadHome())
                                } catch (error: Exception) {
                                    if (error is kotlinx.coroutines.CancellationException)
                                        throw error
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
                        is AppData.Ready -> BikeHome(loaded.data, stationData.updates, tripSession, shared) { shared = null }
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

private class PendingMapTap(val point: GeoPoint, val endpoint: Endpoint?)

private val StationIdsSaver =
    listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() })

private val RelayMapSaver =
    listSaver<Map<String, RelayProgress>, Any>(
        save = { encodeRelayMap(it) },
        restore = { decodeRelayMap(it) },
    )

private val BoundRelaySaver =
    listSaver<BoundRentalRelay?, Any>(
        save = { it?.let(::encodeBoundRelay).orEmpty() },
        restore = { decodeBoundRelay(it) },
    )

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
private fun BikeHome(data: BikeData, updates: StationUpdateClient, session: HomeTripSession, shared: String?, consumed: () -> Unit) {
    var selectedOrigin by rememberSaveable(stateSaver = PlaceSaver) { mutableStateOf<Place?>(null) }
    var selectedDestination by rememberSaveable(stateSaver = PlaceSaver) { mutableStateOf<Place?>(null) }
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val homeScope = rememberCoroutineScope()
    val reports = rememberStationReportEditor()
    val live by data.stations.snapshots.collectAsState()
    val liveData = remember(live) { data.forStations(live) }
    val pinned = session.pinned
    val tripData = pinned?.stations ?: liveData
    val tripSnapshot = tripData.snapshot
    val catalog = live.catalog
    var roadMap by remember(data) { mutableStateOf<CityMap?>(null) }
    var cityMap by remember(live.revision) { mutableStateOf<CityMap?>(null) }
    var mapFailed by remember(live.revision) { mutableStateOf(false) }
    var mapAttempt by remember { mutableIntStateOf(0) }
    fun retryMapLoad() {
        mapFailed = false
        mapAttempt++
    }
    LaunchedEffect(live.revision, mapAttempt) {
        try {
            roadMap = runInterruptible(Dispatchers.IO) { data.map }
            cityMap = runInterruptible(Dispatchers.IO) { liveData.map }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.w("HangHaiBike", "Could not open offline city map", e)
            mapFailed = true
        }
    }
    LaunchedEffect(data) {
        coroutineScope {
            for (name in listOf("network.bin", "streets.walkmap")) {
                launch(Dispatchers.IO) {
                    try {
                        runInterruptible { cachedAsset(appContext, name) }
                    } catch (e: java.io.IOException) {
                        android.util.Log.w("HangHaiBike", "Could not prepare $name in advance", e)
                    }
                }
            }
        }
    }
    val location = rememberHomeLocation()
    var selectedBaseId by rememberSaveable { mutableStateOf(live.baseId) }
    val liveOrigin = selectedOrigin?.let { live.resolve(it, selectedBaseId) } ?: location?.let { Place(it, "当前位置") }
    val liveDestination = selectedDestination?.let { live.resolve(it, selectedBaseId) }
    val origin = pinned?.origin ?: liveOrigin
    val destination = pinned?.destination ?: liveDestination
    var cameraRequest by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(live.revision) {
        selectedOrigin = selectedOrigin?.let { live.resolve(it, selectedBaseId) }
        selectedDestination = selectedDestination?.let { live.resolve(it, selectedBaseId) }
        selectedBaseId = live.baseId
        ImportedShops(appContext).rebind(live)
    }
    val ready = origin != null && destination != null
    val context = androidx.compose.ui.platform.LocalContext.current
    val settings = remember(context) { RentalSettings(context) }
    var rentalTiming by remember(settings) { mutableStateOf(settings.read()) }
    val taxiSettings = remember(appContext) { TaxiSettings(appContext) }
    var taxiPreferences by remember(taxiSettings) { mutableStateOf(taxiSettings.read()) }
    var editingTaxi by rememberSaveable { mutableStateOf(false) }
    fun saveTaxi(value: TaxiPreferences) {
        taxiSettings.save(value)
        taxiPreferences = value
    }
    var editingTiming by rememberSaveable { mutableStateOf(false) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var selectedFare by rememberSaveable(origin, destination) { mutableStateOf(0) }
    val avoidedStore = remember(appContext) { AvoidedStations(appContext) }
    var permanentAvoided by remember(avoidedStore) { mutableStateOf(avoidedStore.all()) }
    var sessionAvoided by
        rememberSaveable(origin, destination, stateSaver = StationIdsSaver) {
            mutableStateOf(emptySet())
        }
    val transferIds =
        remember(catalog) { setOf(catalog.transfer.first.id, catalog.transfer.second.id) }
    val activePermanentAvoided =
        remember(permanentAvoided, transferIds) { (permanentAvoided - transferIds).sorted() }
    val avoided =
        remember(permanentAvoided, sessionAvoided, transferIds) {
            effectiveAvoided(permanentAvoided, sessionAvoided, transferIds)
        }
    fun avoidForTrip(id: String) {
        if (id !in transferIds) {
            session.replan()
            cameraRequest++
            sessionAvoided = sessionAvoided + id
        }
    }
    fun clearTripAvoidance() {
        session.replan()
        cameraRequest++
        sessionAvoided = emptySet()
    }
    fun changePermanentAvoidance(ids: Set<String>) {
        session.replan()
        cameraRequest++
        permanentAvoided = ids
    }
    val results = pinned?.results ?: remember(tripSnapshot.revision, origin, destination, rentalTiming, avoided) {
        HomePlanResults(tripSnapshot.revision) { data.stations.snapshots.value.revision }
    }
    val plans = results.plans
    val plansSnapshot by remember(results) { derivedStateOf { plans.toMap() } }
    var sort by rememberSaveable { mutableStateOf(RouteSort.Time) }
    var comparisonExpanded by rememberSaveable { mutableStateOf(false) }
    var mixedExpanded by rememberSaveable(origin, destination) { mutableStateOf(true) }
    var fareTableMode by rememberSaveable { mutableStateOf(false) }
    var routeFocus by remember(results, taxiPreferences.policy, taxiPreferences.verifiedOnly) {
        mutableStateOf<RouteFocus?>(null)
    }
    val roadChoices = remember(results, taxiPreferences.policy) {
        mutableStateMapOf<MixedOptionKey, String>()
    }
    val taxiOptions = results.taxiOptions.orEmpty()
    val options by remember(plansSnapshot, taxiOptions, taxiPreferences) {
        derivedStateOf {
            val displayed = taxiOptions.map { option ->
                val chosen = roadChoices[option.visualKey()]
                val index = option.roads.indexOfFirst { it.drive.title == chosen }
                if (index > 0) option.copy(roadIndex = index) else option
            }
            routeOptions(plansSnapshot.values, displayed, taxiPreferences)
        }
    }
    val focusedOption = options.firstOrNull { it.visualKey() == routeFocus?.selected }
    val focus = routeFocus?.takeIf { requested && !fareTableMode && focusedOption != null }
    val taxiPreview = focusedOption?.takeIf { focus != null && it.taxi != null }
    val previewLegs = remember(taxiPreview) { taxiPreview?.visualLegs() }
    fun clearRouteFocus() {
        if (routeFocus != null) cameraRequest++
        routeFocus = null
    }
    fun openFareTable() {
        clearRouteFocus()
        fareTableMode = true
    }

    val candidateKeys = remember(options) { options.map(MixedOption::visualKey) }
    LaunchedEffect(candidateKeys, requested) {
        routeFocus?.let { current ->
            if (!requested || current.selected !in candidateKeys) clearRouteFocus()
            else {
                val order = focusOrder(current.order, candidateKeys)
                if (order != current.order) routeFocus = current.copy(order = order)
            }
        }
    }

    var pickerExpanded by rememberSaveable { mutableStateOf(true) }
    var autoCollapseSingleFare by remember { mutableStateOf(false) }
    val plan = if (requested) plans[selectedFare] else null
    var relaysByRoute by
        rememberSaveable(origin, destination, rentalTiming, avoided, stateSaver = RelayMapSaver) {
            mutableStateOf(emptyMap())
        }
    var activeRelay by
        rememberSaveable(origin, destination, rentalTiming, avoided, stateSaver = BoundRelaySaver) {
            mutableStateOf<BoundRentalRelay?>(null)
        }
    val routeKey = remember(plan) { plan?.relayRouteKey() }
    val relay = routeKey?.let { relaysByRoute[it] } ?: RelayProgress()
    val timerStore = remember(appContext) { RideTimerStore(appContext) }
    var timer by remember(timerStore) { mutableStateOf<RideTimerSnapshot?>(null) }
    var timerLoaded by remember(timerStore) { mutableStateOf(false) }
    var islandMode by remember { mutableStateOf(IslandCountdownMode.Disabled) }
    var remindersEnabled by remember { mutableStateOf(false) }
    var needsExactAlarmAccess by remember { mutableStateOf(false) }
    fun refreshChannels() {
        islandMode = timerStore.islandMode
        remindersEnabled = timerStore.remindersEnabled()
        needsExactAlarmAccess = remindersEnabled && timerStore.needsExactAlarmAccess()
    }
    fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT < 31) return
        try {
            context.startActivity(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", context.packageName, null))
            )
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "此设备未提供精确闹钟设置", Toast.LENGTH_SHORT).show()
        }
    }
    fun refreshTimer() {
        timer = timerStore.restore()
        timerLoaded = true
        if (timer != null) refreshChannels()
    }
    LifecycleResumeEffect(timerStore) {
        refreshTimer()
        val stopObserving = timerStore.observeRentalChanges {
            timer = it
            timerLoaded = true
        }
        onPauseOrDispose { stopObserving() }
    }
    val notificationPermission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshTimer()
        }
    fun startTimer(legIndex: Int) {
        val currentPlan = plan ?: return
        val key = routeKey ?: return
        val legs = currentPlan.legs
        val leg = legs.getOrNull(legIndex)?.takeIf { it.mode == TravelMode.Ride } ?: return
        val following = (relaysByRoute[key] ?: RelayProgress()).followingRentalLegs(legs, legIndex)
        val started = timerStore.start(
            rentalTiming.rideLimitMinutes,
            leg.to.name,
            following.map { legs[it].to.name },
        )
        session.pin(tripData, currentPlan, results)
        timerLoaded = true
        activeRelay = BoundRentalRelay(
            currentPlan.fare, key, RentalRelay(started.startedElapsedMs, legIndex, following)
        )
        timer = started
        refreshChannels()
        if (
            Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        )
            notificationPermission.launch(POST_NOTIFICATIONS)
    }
    val rentalOwnerPlan = activeRelay?.let { plans[it.fare] }
    LaunchedEffect(activeRelay, rentalOwnerPlan, relaysByRoute, timer, timerLoaded) {
        val tracked = activeRelay ?: return@LaunchedEffect
        val running = timer
        val ownerProgress = relaysByRoute[tracked.routeKey] ?: RelayProgress()
        when (val sync = syncRentalRelay(tracked, running, timerLoaded, rentalOwnerPlan, ownerProgress)) {
            RentalSyncResult.Waiting -> Unit
            RentalSyncResult.Cleared -> activeRelay = null
            is RentalSyncResult.Active -> {
                val ownerLegs = rentalOwnerPlan?.legs
                if (sync.returnedLegs.isNotEmpty() && ownerLegs != null) {
                    val updatedProgress = ownerProgress.completeReturned(sync.returnedLegs, ownerLegs.size)
                    if (updatedProgress != ownerProgress) {
                        relaysByRoute = relaysByRoute + (tracked.routeKey to updatedProgress)
                    }
                }
                if (sync.bound != tracked) activeRelay = sync.bound
                if (running != null) timerStore.updateFollowingTargets(running, sync.followingTargets)
            }
        }
    }
    var retry by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val failedFares = results.failures
    val loadError = results.error
    val error = loadError ?: if (requested) failedFares[selectedFare] else null
    val frozen = tripSnapshot.revision != live.revision
    val working = requested && !frozen && plan == null && error == null
    val prices = if (frozen) plans.keys.sorted() else results.prices
    var importText by rememberSaveable { mutableStateOf("") }
    var importingTrip by rememberSaveable { mutableStateOf(false) }
    var tripText by rememberSaveable { mutableStateOf("") }
    var choosing by rememberSaveable { mutableStateOf<Endpoint?>(null) }
    var picking by rememberSaveable { mutableStateOf<Endpoint?>(null) }
    var tapped by remember { mutableStateOf<PendingMapTap?>(null) }
    fun cancelPicking() {
        picking = null
        tapped = null
    }
    LaunchedEffect(shared) {
        if (shared != null) {
            reports.close()
            if (choosing != null) {
                importText = shared
            } else {
                tripText = shared
                importingTrip = true
                choosing = null
            }
            cancelPicking()
            consumed()
        }
    }
    var showingSources by remember { mutableStateOf(false) }
    var showingPerformance by rememberSaveable { mutableStateOf(false) }
    var managingPermanentAvoided by rememberSaveable { mutableStateOf(false) }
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
        cancelPicking()
        HomePerformance.event("打开高德")
        launchError = openAmapRoute(context, leg)
    }

    fun update(endpoint: Endpoint, place: Place) {
        HomePerformance.event("更改行程端点")
        clearRouteFocus()
        session.replan()
        cameraRequest++
        val resolved = data.stations.snapshots.value.resolve(place)
        if (endpoint == Endpoint.Origin) selectedOrigin = resolved else selectedDestination = resolved
        requested = false
        comparisonExpanded = false
        pickerExpanded = true
        autoCollapseSingleFare = false
        importText = ""
        choosing = null
        picking = null
        tapped = null
        peek = null
        launchError = null
    }
    val activePicking by rememberUpdatedState(picking)
    val reportPoint = if (reports.pickingPoint) reports.report?.proposed?.point?.geo() else null
    fun reportPin(point: GeoPoint): ReportPoint? = ReportPoint.from(point).also {
        if (it == null) Toast.makeText(appContext, "请在杭海地图范围内选择杭州站点", Toast.LENGTH_SHORT).show()
    }
    val onReportMissing: (GeoPoint) -> Unit = remember(reports) {
        { point ->
            tapped = null
            peek = null
            reportPin(point)?.let { reports.edit(StationReport.missing(it, data.stations.snapshots.value.revision)) }
        }
    }
    val onMapPick: (GeoPoint) -> Unit = remember(reports) {
        { point ->
            if (reports.pickingPoint) reportPin(point)?.let { reports.finishPicking(it) }
            else tapped = PendingMapTap(point, activePicking)
        }
    }
    androidx.activity.compose.BackHandler(enabled = reports.pickingPoint) { reports.finishPicking() }
    val onMapStation: (Station) -> Unit = remember {
        { station ->
            tapped = null
            val place = station.asPlace()
            val endpoint = activePicking
            if (endpoint == null) peek = place else update(endpoint, place)
        }
    }
    LaunchedEffect(tapped, cityMap, mapFailed) {
        val tap = tapped ?: return@LaunchedEffect
        val map = cityMap
        if (map == null && !mapFailed) return@LaunchedEffect
        val name =
            try {
                withContext(Dispatchers.IO) { map?.nameAt(tap.point) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                null
            }
        if (tapped !== tap || liveData.snapshot.revision != data.stations.snapshots.value.revision) return@LaunchedEffect
        if (tap.endpoint != picking) {
            tapped = null
            return@LaunchedEffect
        }
        val place =
            Place(
                tap.point,
                name ?: String.format(Locale.ROOT, "地图选点 %.5f, %.5f", tap.point.lat, tap.point.lon),
            )
        val endpoint = tap.endpoint
        if (endpoint == null) peek = place else update(endpoint, place)
        tapped = null
    }
    LaunchedEffect(picking, reports.pickingPoint) { if (picking != null || reports.pickingPoint) scroll.animateScrollTo(0) }
    fun selectFare(amount: Int) {
        if (!ready) return
        if (pinned == null) selectedOrigin = liveOrigin
        cameraRequest++
        HomePerformance.event("选择方案")
        selectedFare = amount
        launchError = null
        requested = true
        if (loadError != null || amount in failedFares) retry++
    }

    fun focusOption(option: MixedOption) {
        val selected = option.visualKey()
        if (routeFocus?.selected == selected) return
        if (option.taxi == null) selectFare(requireNotNull(option.journey).fare)
        else cameraRequest++
        routeFocus = RouteFocus(selected, routeFocus?.order ?: candidateKeys)
    }

    fun requestPlan() {
        clearRouteFocus()
        fareTableMode = false
        session.replan()
        selectFare(selectedFare)
        pickerExpanded = false
        mixedExpanded = true
        comparisonExpanded = true
        autoCollapseSingleFare = true
    }

    LaunchedEffect(requested, results, live.revision, retry) {
        if (!requested || frozen) return@LaunchedEffect
        val start = origin ?: return@LaunchedEffect
        val end = destination ?: return@LaunchedEffect
        if (!results.publish {
                this.error = null
                failures.clear()
            }) return@LaunchedEffect
        try {
            val fares =
                runInterruptible(Dispatchers.Default) {
                    measureHome(HomeWork.Fares) { data.railway.tripFares(start, end) }
                }
            if (!results.publish {
                    this.prices = fares
                    if (selectedFare !in fares) selectedFare = 0
                }) return@LaunchedEffect
            val tripPlanner = runInterruptible(Dispatchers.Default) { tripData.planner }
            val base = try {
                plans[0] ?: runInterruptible(Dispatchers.Default) {
                    measureHome(HomeWork.Cycling) { tripPlanner.plan(start, end, rentalTiming, avoided) }
                }.also { journey ->
                    if (!results.publish { plans[0] = journey }) return@LaunchedEffect
                }
            } catch (e: NoOutdoorRoute) {
                if (!results.publish { failures[0] = e.message.orEmpty() }) return@LaunchedEffect
                null
            }
            if (!results.publish {
                    if (autoCollapseSingleFare) {
                        autoCollapseSingleFare = false
                        if (fares.size <= 1) {
                            comparisonExpanded = false
                            pickerExpanded = false
                        }
                    }
                }) return@LaunchedEffect
            val planner = data.railway.FarePlanner(
                start, end, rentalTiming, tripPlanner, tripSnapshot.catalog, fares, avoided, base,
            )
            val pending = fares.filter { it > 0 && it !in plans }.toMutableList()
            suspend fun planFare(amount: Int) {
                try {
                    val journey =
                        runInterruptible(Dispatchers.Default) {
                            measureHome(HomeWork.Railway) { planner.plan(amount) }
                        }
                    results.publish { plans[amount] = journey }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: IllegalStateException) {
                    results.publish { failures[amount] = e.message ?: "这一档路线暂时无法计算，请重试" }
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
            results.publish { this.error = if (e is NoOutdoorRoute) e.message else "离线路线读取失败，点规划按钮可重试" }
        }
    }
    val journeyDetails: @Composable () -> Unit = {
        plan?.let { activePlan ->
            val key = checkNotNull(routeKey)
            RouteCard(
                plan = activePlan,
                openNavigation = ::openNavigation,
                avoidedCount = sessionAvoided.size,
                transferIds = transferIds,
                onAvoidStation = ::avoidForTrip,
                onClearAvoided = ::clearTripAvoidance,
                activeLeg = relay.activeLeg,
                completedLegs = relay.completedLegs,
                timerActive = timer != null,
                onSelectLeg = { leg ->
                    if (leg != null) session.pin(tripData, activePlan, results)
                    cameraRequest++
                    val current = relaysByRoute[key] ?: RelayProgress()
                    relaysByRoute = relaysByRoute + (key to current.copy(activeLeg = leg))
                },
                onCompleteLeg = { leg ->
                    session.pin(tripData, activePlan, results)
                    cameraRequest++
                    val current = relaysByRoute[key] ?: RelayProgress()
                    relaysByRoute =
                        relaysByRoute + (key to current.complete(leg, activePlan.legs.size))
                },
                onStartTimerLeg = ::startTimer,
                onRestartRelay = {
                    relaysByRoute = relaysByRoute - key
                    if (activeRelay?.routeKey == key) activeRelay = null
                },
                catalogById = tripSnapshot.catalog.byId,
            )
        }
    }
    val browseActive = focus != null && picking == null && !reports.pickingPoint
    val focusScroll = rememberScrollState()
    LaunchedEffect(browseActive) {
        if (browseActive) focusScroll.scrollTo(0)
    }
    BackHandler(enabled = browseActive && !editingTaxi && !editingTiming && choosing == null && !importingTrip) {
        clearRouteFocus()
    }

    BoxWithConstraints(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter,
    ) {
        val compactScreen = maxHeight < 520.dp
        val mapTransition = updateTransition(browseActive, label = "routeFocusMap")
        val mapHeight by mapTransition.animateDp(transitionSpec = { tween(260) }, label = "mapHeight") { focused ->
            when {
                picking != null || reports.pickingPoint -> (maxHeight * .48f).coerceIn(190.dp, 360.dp)
                focused -> (maxHeight * .53f).coerceAtLeast(150.dp)
                compactScreen -> (maxHeight * .33f).coerceIn(150.dp, 220.dp)
                requested && mixedExpanded && !fareTableMode -> (maxHeight * .24f).coerceIn(150.dp, 190.dp)
                else -> (maxHeight * .30f).coerceIn(175.dp, 240.dp)
            }
        }
        val sideInset by mapTransition.animateDp(transitionSpec = { tween(260) }, label = "sideInset") {
            if (it) 4.dp else 15.dp
        }
        val mapResizing = mapTransition.currentState != mapTransition.targetState
        val showComparison = picking == null && ready && (!requested || comparisonExpanded)
        val fareBadge =
            if (prices.size > 1 && plan != null && (fareTableMode || !mixedExpanded)) {
                if (plan.fare > 0) "${plan.fare}元 · ${prices.size}档" else "0元 · ${prices.size}档"
            } else null

        Column(Modifier.widthIn(max = 650.dp).fillMaxSize().padding(horizontal = sideInset)) {
            AnimatedVisibility(visible = !browseActive) {
                Column {
                    HomeHeader { showingSources = true }
                    if (mapFailed) MapLoadRetry(::retryMapLoad)
                    PerformanceControls(showingPerformance) { showingPerformance = it }
                }
            }
            AnimatedVisibility(
                visible = timer != null,
                enter = expandVertically(tween(200)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(150)),
            ) {
                timer?.let { running ->
                    RideTimerBar(
                        timer = running,
                        islandMode = islandMode,
                        remindersEnabled = remindersEnabled,
                        onExactAlarmSettings = if (needsExactAlarmAccess) ::openExactAlarmSettings else null,
                        onRefresh = ::refreshTimer,
                        onReset = {
                            timer = timerStore.reset(running, rentalTiming.rideLimitMinutes)
                            refreshChannels()
                        },
                        onStop = {
                            timerStore.stop()
                            timer = null
                            activeRelay = null
                        },
                    )
                }
            }
            if (!compactScreen) {
                TripMapSection(
                    cityMap = cityMap,
                    stations = live.overview,
                    roadMap = roadMap,
                    cameraRequest = cameraRequest,
                    origin = origin,
                    destination = destination,
                    plan = plan,
                    taxiPreview = taxiPreview?.visualKey(),
                    taxiRoad = taxiPreview?.road?.drive,
                    previewLegs = previewLegs,
                    onMapPick = onMapPick,
                    onMapStation = onMapStation,
                    onReportMissing = onReportMissing,
                    reportPoint = reportPoint,
                    cancelReportPoint = { reports.finishPicking() },
                    mapHeight = mapHeight,
                    picking = picking,
                    location = location,
                    avoided = avoided,
                    highlightedLeg = relay.activeLeg,
                    routeFocused = browseActive,
                    mapResizing = mapResizing,
                    onCancelPicking = ::cancelPicking,
                )
                Spacer(Modifier.height(10.dp))
            }
            Column(
                Modifier.weight(1f).verticalScroll(if (browseActive) focusScroll else scroll).padding(bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (compactScreen) {
                    TripMapSection(
                        cityMap = cityMap,
                        stations = live.overview,
                        roadMap = roadMap,
                        cameraRequest = cameraRequest,
                        origin = origin,
                        destination = destination,
                        plan = plan,
                        taxiPreview = taxiPreview?.visualKey(),
                        taxiRoad = taxiPreview?.road?.drive,
                        previewLegs = previewLegs,
                        onMapPick = onMapPick,
                        onMapStation = onMapStation,
                        onReportMissing = onReportMissing,
                        reportPoint = reportPoint,
                        cancelReportPoint = { reports.finishPicking() },
                        mapHeight = mapHeight,
                        picking = picking,
                        location = location,
                        avoided = avoided,
                        highlightedLeg = relay.activeLeg,
                        routeFocused = browseActive,
                        mapResizing = mapResizing,
                        onCancelPicking = ::cancelPicking,
                    )
                }
                if (reports.pickingPoint) return@Column
                AnimatedVisibility(
                    visible = !browseActive,
                    enter = expandVertically(tween(230)) + fadeIn(tween(220)),
                    exit = shrinkVertically(tween(190)) + fadeOut(tween(160)),
                ) {
                    TripPicker(
                        liveOrigin,
                        liveDestination,
                        working,
                        onSelect = {
                            cancelPicking()
                            importText = ""
                            choosing = it
                        },
                        onImport = { launch ->
                            cancelPicking()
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
                            clearRouteFocus()
                            session.replan()
                            cameraRequest++
                            selectedOrigin = liveDestination
                            selectedDestination = liveOrigin
                            requested = false
                            comparisonExpanded = false
                            pickerExpanded = true
                            autoCollapseSingleFare = false
                            launchError = null
                        },
                        onPlan = ::requestPlan,
                        rentalTiming = rentalTiming,
                        editTiming = { editingTiming = true },
                        planned = plan != null,
                        compact = !pickerExpanded,
                        onToggleCompact = { pickerExpanded = !pickerExpanded },
                        fareBadge = fareBadge,
                        onOpenComparison =
                            if (prices.size > 1) {
                                { if (fareTableMode) comparisonExpanded = true else mixedExpanded = true }
                            } else null,
                    )
                }
                if (frozen) {
                    TextButton(onClick = ::requestPlan) { Text("使用最新站点重新规划") }
                }
                if (ready && !requested && !fareTableMode) {
                    TextButton(onClick = ::openFareTable) { Text("票价明细") }
                }
                if (requested && fareTableMode && !comparisonExpanded && prices.size <= 1) {
                    TextButton(onClick = {
                        fareTableMode = false
                        mixedExpanded = true
                    }) { Text("返回比价卡片") }
                }
                AnimatedVisibility(
                    visible = fareTableMode && showComparison,
                    enter = expandVertically(tween(240)) + fadeIn(tween(200)),
                    exit = shrinkVertically(tween(220)) + fadeOut(tween(160)),
                ) {
                    Column {
                        TextButton(onClick = {
                            fareTableMode = false
                            mixedExpanded = true
                        }) { Text("返回比价卡片") }
                        RouteComparison(
                            plans = plansSnapshot,
                            sort = sort,
                            expanded = comparisonExpanded,
                            selectedFare = plan?.fare,
                            pending =
                                requested && !frozen &&
                                    loadError == null &&
                                    plansSnapshot.size + failedFares.size < prices.size,
                            onToggle = {
                                comparisonExpanded = !comparisonExpanded
                                autoCollapseSingleFare = false
                                if (comparisonExpanded && !requested) selectFare(0)
                            },
                            onSort = {
                                if (!requested) selectFare(0)
                                autoCollapseSingleFare = false
                                sort = it
                                comparisonExpanded = true
                            },
                            onSelect = { fare ->
                                selectFare(fare)
                                autoCollapseSingleFare = false
                                comparisonExpanded = false
                                pickerExpanded = false
                            },
                        )
                    }
                }
                if (requested && picking == null && !fareTableMode && origin != null && destination != null) {
                    TaxiComparison(
                        results, tripData, live.revision, origin, destination, rentalTiming, avoided, taxiPreferences,
                        onOrder = { saveTaxi(taxiPreferences.copy(order = it)) },
                        onSettings = { editingTaxi = true },
                        expanded = mixedExpanded,
                        onExpanded = { mixedExpanded = it },
                        options = options,
                        focus = focus,
                        onSelect = ::focusOption,
                        onPage = { if (routeFocus != null) focusOption(it) },
                        onRoad = { option, road ->
                            val key = option.visualKey()
                            if (routeFocus?.selected == key) roadChoices[key] = road.drive.title
                        },
                        onOverview = ::clearRouteFocus,
                        navigate = ::openNavigation,
                        journeyDetails = journeyDetails,
                    )
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                AnimatedVisibility(
                    visible = working && !comparisonExpanded,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(140)),
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border =
                            BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                            ),
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("正在重新规划路线…", style = MaterialTheme.typography.titleSmall)
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }
                AnimatedVisibility(
                    visible = plan != null && !browseActive && (fareTableMode || !mixedExpanded),
                    enter = expandVertically(tween(240)) + fadeIn(tween(220)),
                    exit = shrinkVertically(tween(180)) + fadeOut(tween(150)),
                ) {
                    journeyDetails()
                }
                if (plan == null && sessionAvoided.isNotEmpty()) {
                    TemporaryAvoidanceNotice(sessionAvoided.size, ::clearTripAvoidance)
                }
                if (activePermanentAvoided.isNotEmpty()) {
                    PermanentAvoidanceNotice(activePermanentAvoided.size) {
                        managingPermanentAvoided = true
                    }
                }
            }
        }
    }
    if (editingTiming) {
        RentalSettingsDialog(rentalTiming, dismiss = { editingTiming = false }, editTaxi = { editingTaxi = true }) { timing ->
            if (timing != rentalTiming) {
                session.replan()
                cameraRequest++
                settings.save(timing)
                rentalTiming = timing
            }
            editingTiming = false
        }
    }
    if (editingTaxi) TaxiSettingsDialog(
        taxiPreferences,
        dismiss = { editingTaxi = false },
        showFareTable = if (ready) {
            {
                editingTaxi = false
                openFareTable()
                comparisonExpanded = true
            }
        } else null,
        save = {
            saveTaxi(it)
            editingTaxi = false
        },
    )
    if (importingTrip)
        AmapImportSheet(
            liveOrigin,
            liveDestination,
            tripText,
            { tripText = it },
            { importingTrip = false },
        ) { start, end, planNow ->
            if (planNow) {
                clearRouteFocus()
                fareTableMode = false
                mixedExpanded = true
                session.replan()
                cameraRequest++
            }
            if (start != null && (start != liveOrigin || planNow)) update(Endpoint.Origin, start)
            if (planNow && start == null && selectedOrigin == null) selectedOrigin = liveOrigin
            if (end != null && end != liveDestination) update(Endpoint.Destination, end)
            selectedFare = 0
            requested = planNow
            comparisonExpanded = planNow
            autoCollapseSingleFare = planNow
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
            cityMap,
            importText,
            which,
            (if (which == Endpoint.Origin) liveOrigin?.point else liveDestination?.point)
                ?: location
                ?: liveOrigin?.point
                ?: liveDestination?.point,
            { choosing = null },
            {
                choosing = null
                picking = which
            },
            { update(which, it) },
            if (mapFailed) ::retryMapLoad else null,
            live,
        )
    }
    if (showingSources)
        SourcesSheet(
            catalog,
            live.version,
            updates.status,
            { homeScope.launch { updates.check(force = true) } },
            {
                showingSources = false
                reports.list()
            },
            {
                showingSources = false
                showingPerformance = true
            },
        ) {
            showingSources = false
        }
    if (managingPermanentAvoided) {
        LaunchedEffect(activePermanentAvoided) {
            if (activePermanentAvoided.isEmpty()) managingPermanentAvoided = false
        }
        AlertDialog(
            onDismissRequest = { managingPermanentAvoided = false },
            title = { Text("长期避开站点") },
            text = {
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(activePermanentAvoided, key = { it }) { id ->
                        val station = catalog.byId[id]
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    station?.displayName ?: id,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                val subtitle =
                                    station?.let {
                                        listOfNotNull(
                                                it.city.takeIf(String::isNotBlank),
                                                it.number?.takeIf(String::isNotBlank)?.let { n -> "站号 $n" },
                                                it.address.takeIf(String::isNotBlank),
                                            )
                                            .joinToString(" · ")
                                    } ?: "站点编号 $id"
                                Text(
                                    subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(
                                onClick = { changePermanentAvoidance(avoidedStore.set(id, false)) }
                            ) {
                                Text("恢复")
                            }
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        changePermanentAvoidance(avoidedStore.clear())
                        managingPermanentAvoided = false
                    }
                ) {
                    Text("全部恢复")
                }
            },
            confirmButton = {
                TextButton(onClick = { managingPermanentAvoided = false }) { Text("关闭") }
            },
        )
    }
    LaunchedEffect(live.revision) { peek = peek?.let(live::resolve) }
    peek?.let(live::resolve)?.let { place ->
        key(place, live.revision) {
            StationPeekSheet(
                place = place,
                station = place.stationId?.let(catalog.byId::get),
                transferIds = transferIds,
                permanentAvoided = permanentAvoided,
                avoided = avoided,
                hasTrip = requested && ready,
                nearby = { selected, excluded ->
                    liveData.planner.nearbyStations(
                        selected.point,
                        excludeStationId = selected.stationId,
                        avoided = excluded,
                    )
                },
                onInspect = { peek = it },
                onSelect = ::update,
                onTogglePermanent = { changePermanentAvoidance(avoidedStore.toggle(it)) },
                onAvoid = {
                    avoidForTrip(it)
                    peek = null
                },
                onNavigate = {
                    peek = null
                    launchError = openAmapRoute(context, amapRouteIntent(null, it, AmapMode.Ride))
                },
                onReport = { station ->
                    peek = null
                    reports.edit(StationReport.existing(station, live.revision))
                },
                onDismiss = { peek = null },
            )
        }
    }
    StationReportSheet(reports)
}

@Composable
private fun TripMapSection(
    cityMap: CityMap?,
    roadMap: CityMap?,
    cameraRequest: Int,
    stations: StationOverview,
    origin: Place?,
    destination: Place?,
    plan: Journey?,
    taxiPreview: MixedOptionKey?,
    taxiRoad: DriveEstimate?,
    previewLegs: List<VisualLeg>?,
    onMapPick: (GeoPoint) -> Unit,
    onMapStation: (Station) -> Unit,
    onReportMissing: (GeoPoint) -> Unit,
    reportPoint: GeoPoint?,
    cancelReportPoint: () -> Unit,
    mapHeight: Dp,
    picking: Endpoint?,
    location: GeoPoint?,
    avoided: Set<String>,
    highlightedLeg: Int?,
    routeFocused: Boolean,
    mapResizing: Boolean,
    onCancelPicking: () -> Unit,
) {
    RouteMap(
        roadMap,
        stations,
        origin,
        destination,
        plan,
        onMapPick,
        onMapStation,
        Modifier.fillMaxWidth().height(mapHeight),
        if (reportPoint != null) "上报位置" else picking?.label,
        location,
        avoidedStations = avoided,
        highlightedLeg = highlightedLeg,
        labelStore = cityMap,
        cameraRequest = cameraRequest,
        onReportMissing = onReportMissing,
        reportPoint = reportPoint,
        taxiPreview = taxiPreview,
        taxiRoad = taxiRoad,
        previewLegs = previewLegs,
        routeFocused = routeFocused,
        mapResizing = mapResizing,
    )
    if (reportPoint != null) {
        Text("轻点地图选择上报位置")
        TextButton(onClick = cancelReportPoint) { Text("取消选择上报位置") }
    } else if (picking != null) TextButton(onClick = onCancelPicking) { Text("取消地图选点") }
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
