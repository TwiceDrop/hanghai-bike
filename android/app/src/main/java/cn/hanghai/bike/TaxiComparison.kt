package cn.hanghai.bike

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

internal suspend fun HomePlanResults.publishTaxi(options: List<MixedOption>): Boolean =
    withContext(Dispatchers.Main.immediate) {
        currentCoroutineContext().ensureActive()
        publish { taxiOptions = options }
    }

@Composable
internal fun TaxiComparison(
    results: HomePlanResults,
    stations: HomeStationData,
    live: StationRevision,
    start: Place,
    end: Place,
    timing: RentalTiming,
    avoided: Set<String>,
    preferences: TaxiPreferences,
    onOrder: (TaxiOrder) -> Unit,
    onSettings: () -> Unit,
    onFare: (Int) -> Unit,
    navigate: (JourneyLeg) -> Unit,
) {
    val context = LocalContext.current
    var expanded by rememberSaveable(start, end) { mutableStateOf(false) }
    var refresh by remember(results) { mutableIntStateOf(0) }
    var lastRefresh by remember(results) { mutableIntStateOf(0) }
    val client = remember(preferences.apiKey) { TaxiEstimates(preferences.apiKey) }
    val base = results.plans[0]
    val ready = base != null || results.error != null || 0 in results.failures
    val frozen = results.revision != live
    var busy by remember(results, expanded, live) { mutableStateOf(false) }
    var problem by remember(results, expanded, live) { mutableStateOf(false) }
    // Preserve the local graph work when only a network quote is refreshed.
    var local by
        remember(results, preferences.policy, base, ready) {
            mutableStateOf<List<MixedOption>?>(null)
        }
    LaunchedEffect(expanded, ready, results, base, live, preferences.policy, client, refresh) {
        if (!expanded || frozen) return@LaunchedEffect
        busy = true
        problem = false
        val now = ZonedDateTime.now(ZoneId.of("Asia/Shanghai"))
        try {
            val gap = start.point.distanceTo(end.point)
            if (local == null) {
                // Long trips can compare a direct car while the offline bike/rail graphs are still
                // loading.
                val showDirect =
                    offerTaxi(base, gap, preferences.policy) &&
                        (ready ||
                            gap > preferences.policy.longMetres ||
                            preferences.policy.lessCycling)
                val provisional =
                    if (showDirect) listOf(directTaxi(start, end, now)) else emptyList()
                if (!results.publishTaxi(provisional)) return@LaunchedEffect
            }
            if (!ready) return@LaunchedEffect
            val cached = local
            val options =
                if (cached == null)
                    runInterruptible(Dispatchers.Default) {
                        stations.mixedPlanner.options(
                            start,
                            end,
                            base,
                            timing,
                            avoided,
                            preferences.policy,
                            now,
                        )
                    }
                else
                    cached.map { option ->
                        option.copy(quote = option.taxi?.let { TaxiTariff().quote(it, now) })
                    }
            if (!results.publishTaxi(options)) return@LaunchedEffect
            local = options
            val bypassCache = lastRefresh != refresh
            lastRefresh = refresh
            val enhanced = client.enhance(options, now, bypassCache)
            results.publishTaxi(enhanced)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            problem = true
        } finally {
            busy = false
        }
    }
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("骑行与打车对比", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "收起比价" else "查看比价")
                }
            }
            if (expanded) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (order in TaxiOrder.entries) FilterChip(
                        preferences.order == order,
                        { onOrder(order) },
                        { Text(order.label) },
                    )
                }
                Row {
                    TextButton(onClick = onSettings) { Text("打车规划偏好") }
                    TextButton(onClick = { refresh++ }, enabled = ready && !busy && !frozen) {
                        Text("刷新估价")
                    }
                }
                if (busy || !ready) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (problem) Text("暂时无法完成混合比价，可刷新重试。")
                if (frozen) Text("沿用进行中行程的站点与估价")
                val baseline = base?.let { MixedOption(TaxiTemplate.Baseline, it) }
                val taxi = results.taxiOptions
                if (ready && !busy && taxi != null && taxi.isEmpty()) Text("当前阈值内优先步骑，可在偏好中选择尽量少骑。")
                val options =
                    rankedMixed(
                        results.plans.values.map { MixedOption(TaxiTemplate.Baseline, it) } +
                            taxi.orEmpty(),
                        preferences.order,
                        preferences.verifiedOnly,
                    )
                for (option in options) {
                    HorizontalDivider()
                    val segment = option.taxi
                    if (segment == null) {
                        val fare = requireNotNull(option.journey).fare
                        TextButton(onClick = { onFare(fare) }) {
                            Text(
                                "${if (fare > 0) "轨道接驳" else "纯步骑"} · ${option.minutes} 分钟 · $fare 元 · 骑 ${km(option.rideMetres)}"
                            )
                        }
                    } else {
                        val close =
                            options.any {
                                it !== option && it.taxi != null && option.price.closeTo(it.price)
                            }
                        TaxiOptionRow(option, baseline, close, navigate) {
                            Toast.makeText(context, openTaxi(context, segment), Toast.LENGTH_LONG)
                                .show()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TaxiOptionRow(
    option: MixedOption,
    base: MixedOption?,
    close: Boolean,
    navigate: (JourneyLeg) -> Unit,
    hail: () -> Unit,
) {
    val segment = requireNotNull(option.taxi)
    val quote = requireNotNull(option.quote)
    var details by
        rememberSaveable(
            option.template.name,
            segment.pickup.point.lon,
            segment.dropoff.point.lon,
            segment.pickup.point.lat,
            segment.dropoff.point.lat,
        ) {
            mutableStateOf(false)
        }
    Text(
        "${option.template.title} · 约 ${option.minutes} 分钟",
        style = MaterialTheme.typography.titleSmall,
    )
    Text(
        "${yuan(option.price.low)}–${yuan(option.price.high)} 元 · 骑 ${km(option.rideMetres)}" +
            if (close) " · 价格接近" else ""
    )
    Text(
        quote.basis.label + " · 车程约 ${km(quote.metres.toDouble())}",
        style = MaterialTheme.typography.bodySmall,
    )
    if (option.template == TaxiTemplate.RideFirst)
        Text("按当前时段估算，还车前可刷新", style = MaterialTheme.typography.bodySmall)
    if (option.estimatedAccess) Text("部分步骑接入为粗估，需现场确认")
    if (base != null) {
        val diff = option.relativeTo(base)
        Text(
            "较纯步骑约${if (diff.cents >= 0) "多花" else "少花"} ${yuan(abs(diff.cents))} 元，" +
                "${if (diff.minutesSaved >= 0) "省" else "多用"} ${abs(diff.minutesSaved)} 分钟，" +
                "${if (diff.metresSaved >= 0) "少骑" else "多骑"} ${km(abs(diff.metresSaved))}"
        )
    } else Text("当前无可比较的纯步骑基线")
    Text("上车 · ${segment.pickup.name} → 下车 · ${segment.dropoff.name}")
    Row {
        TextButton(onClick = hail) { Text("去高德打车") }
        if (option.journey != null)
            TextButton(onClick = { details = !details }) { Text(if (details) "收起接驳" else "查看步骑接驳") }
    }
    if (details) {
        val access = requireNotNull(option.connection)
        val legs = requireNotNull(option.journey).legs
        for (leg in
            if (option.template == TaxiTemplate.RideFirst) legs + access
            else listOf(access) + legs) {
            TextButton(onClick = { navigate(leg) }) {
                Text(
                    "${leg.mode.amapMode?.label} · ${leg.from.name} → ${leg.to.name} · ${formatDistance(leg.path.metres)}"
                )
            }
        }
    }
    Text("含约 5 分钟候车，停靠位置和订单价请在高德确认。上下车点将复制到剪贴板。", style = MaterialTheme.typography.bodySmall)
}
