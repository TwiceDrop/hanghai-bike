package cn.hanghai.bike

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.time.ZoneId
import java.time.ZonedDateTime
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
    expanded: Boolean,
    onExpanded: (Boolean) -> Unit,
    selectedTaxi: MixedOptionKey?,
    onSelect: (MixedOption) -> Unit,
    onClearTaxi: () -> Unit,
    navigate: (JourneyLeg) -> Unit,
) {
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
    TaxiResultList(
        expanded = expanded,
        onExpanded = onExpanded,
        options =
            rankedMixed(
                results.plans.values.map { MixedOption(TaxiTemplate.Baseline, it) } +
                    results.taxiOptions.orEmpty(),
                preferences.order,
                preferences.verifiedOnly,
            ),
        baseline = base?.let { MixedOption(TaxiTemplate.Baseline, it) },
        order = preferences.order,
        onOrder = onOrder,
        onSettings = onSettings,
        pending = busy || !ready,
        message =
            when {
                problem -> "暂时无法完成比价"
                frozen -> "沿用进行中行程的估价"
                ready && !busy && results.taxiOptions?.isEmpty() == true -> "当前阈值内优先步骑"
                else -> null
            },
        refresh = { refresh++ },
        canRefresh = ready && !busy && !frozen,
        selectedTaxi = selectedTaxi,
        onSelect = onSelect,
        onClearTaxi = onClearTaxi,
        navigate = navigate,
    )
}
