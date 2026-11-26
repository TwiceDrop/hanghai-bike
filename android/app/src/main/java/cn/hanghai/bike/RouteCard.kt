package cn.hanghai.bike

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.ceil

internal fun relayFocus(count: Int, active: Int?, completed: Set<Int>): Int? {
    val firstPending = (0 until count).firstOrNull { it !in completed } ?: return null
    return active?.takeIf { it in 0 until count } ?: firstPending
}

internal data class RelayProgress(
    val activeLeg: Int? = null,
    val completedLegs: Set<Int> = emptySet(),
) {
    fun followingRentalLegs(legs: List<JourneyLeg>, currentLeg: Int): List<Int> =
        (currentLeg + 1 until legs.size)
            .filter { it !in completedLegs && legs[it].mode == TravelMode.Ride }

    fun complete(index: Int, count: Int): RelayProgress {
        if (index !in 0 until count) return this
        val done = completedLegs + index
        val next =
            (index + 1 until count).firstOrNull { it !in done } ?: relayFocus(count, null, done)
        return RelayProgress(next, done)
    }

    fun completeReturned(indices: List<Int>, count: Int): RelayProgress =
        indices.fold(this) { progress, i ->
            if (i in progress.completedLegs) progress else progress.complete(i, count)
        }
}

// Indices belong to the itinerary on which the timer was started. Labels can repeat.
internal data class RentalRelay(
    val startedElapsedMs: Long,
    val currentLeg: Int,
    val followingLegs: List<Int>,
) {
    fun followingTargets(legs: List<JourneyLeg>) = followingLegs.map { legs[it].to.name }

    fun afterReset(legs: List<JourneyLeg>, timer: RideTimerSnapshot): RentalRelay? {
        val previous = legs.getOrNull(currentLeg)?.takeIf { it.mode == TravelMode.Ride } ?: return null
        if (followingLegs.any { it <= currentLeg || legs.getOrNull(it)?.mode != TravelMode.Ride })
            return null
        if (timer.startedElapsedMs == startedElapsedMs)
            return takeIf { previous.to.name == timer.targetStation }
        val consumed = followingLegs.size - timer.followingTargets.size
        if (consumed < 0) return null
        val current = if (consumed == 0) currentLeg else followingLegs[consumed - 1]
        val updated = RentalRelay(timer.startedElapsedMs, current, followingLegs.drop(consumed))
        return updated.takeIf {
            legs[current].to.name == timer.targetStation &&
                it.followingTargets(legs) == timer.followingTargets
        }
    }

    fun returnedBefore(updated: RentalRelay): List<Int> {
        val consumed = followingLegs.size - updated.followingLegs.size
        return if (consumed > 0) listOf(currentLeg) + followingLegs.take(consumed - 1)
        else emptyList()
    }
}

/** Stable across re-planning and recreation when the same ordered legs are available. */
internal fun Journey.relayRouteKey(): String = buildString {
    fun text(value: String) {
        append(value.length).append(':').append(value)
    }
    fun place(value: Place) {
        text(value.stationId.orEmpty())
        text(value.name)
        append(value.point.lon).append(',').append(value.point.lat).append('|')
    }
    append(fare).append('|').append(rentalTiming.rideLimitMinutes).append('|')
    text(rentalTiming.pace.name)
    text(rentalTiming.style.name)
    place(origin)
    place(destination)
    for (leg in legs) {
        text(leg.mode.name)
        place(leg.from)
        place(leg.to)
        text(leg.train?.line.orEmpty())
        append(leg.renewAfter).append('|')
    }
}

internal data class BoundRentalRelay(val fare: Int, val routeKey: String, val relay: RentalRelay)

internal sealed interface RentalSyncResult {
    data object Waiting : RentalSyncResult

    data object Cleared : RentalSyncResult

    data class Active(
        val bound: BoundRentalRelay,
        val returnedLegs: List<Int>,
        val followingTargets: List<String>,
    ) : RentalSyncResult
}

internal fun syncRentalRelay(
    tracked: BoundRentalRelay?,
    timer: RideTimerSnapshot?,
    timerLoaded: Boolean,
    ownerPlan: Journey?,
    relayForOwner: RelayProgress,
): RentalSyncResult {
    if (tracked == null || !timerLoaded) return RentalSyncResult.Waiting
    val running = timer ?: return RentalSyncResult.Cleared
    val plan = ownerPlan ?: return RentalSyncResult.Waiting
    if (plan.fare != tracked.fare || plan.relayRouteKey() != tracked.routeKey)
        return RentalSyncResult.Cleared
    val legs = plan.legs
    val current = tracked.relay.afterReset(legs, running) ?: return RentalSyncResult.Cleared
    val returned = tracked.relay.returnedBefore(current)
    val progressed = relayForOwner.completeReturned(returned, legs.size)
    val updated = current.copy(followingLegs = progressed.followingRentalLegs(legs, current.currentLeg))
    return RentalSyncResult.Active(
        bound = tracked.copy(relay = updated),
        returnedLegs = returned,
        followingTargets = updated.followingTargets(legs),
    )
}

internal fun encodeRelayMap(relays: Map<String, RelayProgress>): List<Any> {
    if (relays.isEmpty()) return emptyList()
    return buildList {
        add(relays.size)
        for ((routeKey, progress) in relays) {
            add(routeKey)
            add(progress.activeLeg ?: -1)
            add(progress.completedLegs.size)
            for (leg in progress.completedLegs) add(leg)
        }
    }
}

internal fun decodeRelayMap(encoded: List<Any>): Map<String, RelayProgress> {
    val count = encoded.firstOrNull() as? Int ?: return emptyMap()
    if (count !in 0..(encoded.size - 1) / 3) return emptyMap()
    var pos = 1
    return buildMap(count) {
        repeat(count) {
            val routeKey = encoded.getOrNull(pos++) as? String ?: return emptyMap()
            val active = encoded.getOrNull(pos++) as? Int ?: return emptyMap()
            val doneCount = encoded.getOrNull(pos++) as? Int ?: return emptyMap()
            if (doneCount !in 0..(encoded.size - pos)) return emptyMap()
            val done =
                buildSet(doneCount) {
                    repeat(doneCount) {
                        add(encoded[pos++] as? Int ?: return emptyMap())
                    }
                }
            put(routeKey, RelayProgress(active.takeIf { it >= 0 }, done))
        }
    }
}

internal fun encodeBoundRelay(bound: BoundRentalRelay): List<Any> =
    buildList(4 + bound.relay.followingLegs.size) {
        add(bound.fare)
        add(bound.routeKey)
        add(bound.relay.startedElapsedMs)
        add(bound.relay.currentLeg)
        addAll(bound.relay.followingLegs)
    }

internal fun decodeBoundRelay(encoded: List<Any>): BoundRentalRelay? {
    if (encoded.size < 4) return null
    val fare = encoded[0] as? Int ?: return null
    val routeKey = encoded[1] as? String ?: return null
    val started = encoded[2] as? Long ?: return null
    val currentLeg = encoded[3] as? Int ?: return null
    val following = encoded.subList(4, encoded.size).map { it as? Int ?: return null }
    return BoundRentalRelay(fare, routeKey, RentalRelay(started, currentLeg, following))
}

@Composable
internal fun RouteCard(plan: Journey, openNavigation: (JourneyLeg) -> Unit) =
    RouteCard(plan, openNavigation, activeLeg = null)

@Composable
internal fun RouteCard(
    plan: Journey,
    openNavigation: (JourneyLeg) -> Unit,
    avoidedCount: Int = 0,
    transferIds: Set<String> = emptySet(),
    onAvoidStation: (String) -> Unit = {},
    onClearAvoided: () -> Unit = {},
) =
    RouteCard(
        plan,
        openNavigation,
        avoidedCount,
        transferIds,
        onAvoidStation,
        activeLeg = null,
        onClearAvoided = onClearAvoided,
    )

@Composable
internal fun RouteCard(
    plan: Journey,
    openNavigation: (JourneyLeg) -> Unit,
    avoidedCount: Int = 0,
    transferIds: Set<String> = emptySet(),
    onAvoidStation: (String) -> Unit = {},
    onClearAvoided: () -> Unit = {},
    activeLeg: Int? = null,
    completedLegs: Set<Int> = emptySet(),
    timerActive: Boolean = false,
    timerBoundToRoute: Boolean = timerActive,
    onSelectLeg: (Int?) -> Unit = {},
    onCompleteLeg: (Int) -> Unit = {},
    onStartTimer: (String?) -> Unit = {},
    onRestartRelay: () -> Unit = {},
) = RouteCard(
    plan, openNavigation, avoidedCount, transferIds, onAvoidStation, onClearAvoided,
    activeLeg, completedLegs, timerActive, onSelectLeg, onCompleteLeg, onStartTimer, onRestartRelay,
    catalogById = mapOf(plan.returnStation.id to plan.returnStation),
    timerBoundToRoute = timerBoundToRoute,
)

@Composable
internal fun RouteCard(
    plan: Journey,
    openNavigation: (JourneyLeg) -> Unit,
    avoidedCount: Int = 0,
    transferIds: Set<String> = emptySet(),
    onAvoidStation: (String) -> Unit = {},
    onClearAvoided: () -> Unit = {},
    activeLeg: Int? = null,
    completedLegs: Set<Int> = emptySet(),
    timerActive: Boolean = false,
    onSelectLeg: (Int?) -> Unit = {},
    onCompleteLeg: (Int) -> Unit = {},
    onStartTimer: (String?) -> Unit = {},
    onRestartRelay: () -> Unit = {},
    catalogById: Map<String, Station>,
    onStartTimerLeg: ((Int) -> Unit)? = null,
    timerBoundToRoute: Boolean = timerActive,
) {
    val dark = isSystemInDarkTheme()
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val focusIndex = relayFocus(plan.legs.size, activeLeg, completedLegs)
    val hasRide = remember(plan) { plan.legs.any { it.mode == TravelMode.Ride } }
    val rideMetres =
        remember(plan) { plan.legs.sumOf { if (it.mode == TravelMode.Ride) it.path.metres else 0.0 } }
    val stats =
        remember(plan, hasRide, rideMetres) {
            buildList {
                add("步行 ${formatDistance(plan.walkMetres)}")
                if (hasRide) add("骑行 ${formatDistance(rideMetres)}")
                if (plan.fare > 0) add("轨道 ${plan.legs.sumOf { it.train?.stops ?: 0 }} 站")
            }.joinToString(" · ")
        }
    val summaryAccent =
        when {
            plan.fare > 0 -> if (dark) Color(0xFF9CB8F5) else Color(0xFF4867AD)
            plan.legs.any { it.mode == TravelMode.Transfer } ->
                if (dark) Color(0xFFE7A976) else TransferOrange
            hasRide -> legAccentColor(plan.legs.first { it.mode == TravelMode.Ride }, dark)
            else -> colors.primary
        }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.65f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            val title =
                when {
                    plan.fare > 0 -> "轨道接驳 · ${plan.fare} 元"
                    plan.legs.any { it.mode == TravelMode.Transfer } -> "跨城换骑"
                    plan.legs.none { it.mode == TravelMode.Ride } -> "全程步行"
                    else -> "同城骑行"
                }

            // 1. Clean Swiss-grid summary header with tabular total duration.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (plan.legs.isEmpty()) "起终点重合" else title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (plan.legs.isNotEmpty()) {
                    Column(horizontalAlignment = Alignment.End) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            if (plan.hasEstimates) {
                                Text(
                                    text = "粗估 ",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 3.dp),
                                )
                            }
                            Text(
                                text = "${plan.minutes}",
                                style =
                                    tabularStyle(
                                        MaterialTheme.typography.headlineMedium.copy(
                                            fontSize = 26.sp,
                                            lineHeight = 28.sp,
                                        )
                                    ),
                                fontWeight = FontWeight.Bold,
                                color = summaryAccent,
                            )
                            Text(
                                text = " 分钟",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 3.dp),
                            )
                        }
                    }
                }
            }

            if (plan.legs.isNotEmpty()) {
                Text(stats, Modifier.horizontalScroll(rememberScrollState()),
                    maxLines = 1, style = tabularStyle(MaterialTheme.typography.bodySmall), color = colors.onSurfaceVariant)
            }
            if (hasRide) {
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Text("还车点 · ${plan.returnStation.displayName}", style = tabularStyle(MaterialTheme.typography.titleSmall))
                    plan.returnStation.number?.takeIf(String::isNotBlank)?.let { code ->
                        StationBadge(code, summaryAccent, onClick = { copyStationCode(context, code) })
                    }
                }
            }
            if (avoidedCount > 0) {
                Spacer(Modifier.height(6.dp))
                TemporaryAvoidanceNotice(avoidedCount, onClearAvoided)
            }

            if (plan.legs.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                HorizontalTransitProgress(
                    plan = plan,
                    focusIndex = focusIndex,
                    completedLegs = completedLegs,
                    dark = dark,
                    onSelectLeg = onSelectLeg,
                )
                Spacer(Modifier.height(12.dp))
                // Outgoing leg indices are only valid within their own itinerary.
                key(plan) {
                    ActiveLegHeroCard(
                        plan = plan,
                        focusIndex = focusIndex,
                        catalogById = catalogById,
                        transferIds = transferIds,
                        timerActive = timerActive,
                        timerBoundToRoute = timerBoundToRoute,
                        dark = dark,
                        openNavigation = openNavigation,
                        onSelectLeg = onSelectLeg,
                        onCompleteLeg = onCompleteLeg,
                        onStartTimer = onStartTimerLeg ?: { onStartTimer(plan.legs[it].to.name) },
                        onRestartRelay = onRestartRelay,
                        onAvoidStation = onAvoidStation,
                    )
                }

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "全程明细 · ${plan.legs.size} 段",
                        style = tabularStyle(MaterialTheme.typography.labelLarge),
                        color = colors.onSurfaceVariant,
                    )
                    if (activeLeg != null) {
                        Text(
                            text = "取消地图高亮",
                            modifier =
                                Modifier.clip(RoundedCornerShape(6.dp))
                                    .clickable { onSelectLeg(null) }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.primary,
                        )
                    } else {
                        Text(
                            text = "点路段切换地图高亮",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(0.8.dp, colors.outlineVariant.copy(alpha = 0.55f)),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        for ((index, leg) in plan.legs.withIndex()) {
                            if (index > 0) {
                                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.45f))
                            }
                            RouteLegTimelineRow(
                                leg = leg,
                                stage = legStage(index, focusIndex, completedLegs),
                                highlighted = index == activeLeg,
                                pace = plan.rentalTiming.pace,
                                timing = plan.rentalTiming,
                                dark = dark,
                                onToggleHighlight = {
                                    onSelectLeg(if (index == activeLeg) null else index)
                                },
                                onNavigate = {
                                    onSelectLeg(index)
                                    openNavigation(leg)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RouteLegTimelineRow(
    leg: JourneyLeg,
    stage: LegStage,
    highlighted: Boolean,
    pace: RidePace,
    timing: RentalTiming,
    dark: Boolean,
    onToggleHighlight: () -> Unit,
    onNavigate: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = legAccentColor(leg, dark)
    val rowBg = if (highlighted) accent.copy(alpha = if (dark) 0.14f else 0.08f) else Color.Transparent
    val contentAlpha = if (stage == LegStage.Completed && !highlighted) 0.62f else 1f
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .background(rowBg)
                .clickable(onClick = onToggleHighlight)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Canvas(modifier = Modifier.size(18.dp)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            when (stage) {
                LegStage.Completed -> {
                    drawCircle(
                        color = (if (dark) Color(0xFF7FD1B2) else HangzhouGreen).copy(alpha = 0.85f),
                        radius = 7.5.dp.toPx(),
                        center = center,
                    )
                    drawCheckMark(center, 4.dp.toPx(), colors.surface, 1.6.dp)
                }
                LegStage.Current -> {
                    drawCircle(accent.copy(alpha = 0.2f), 8.5.dp.toPx(), center)
                    drawCircle(accent, 4.5.dp.toPx(), center)
                }
                LegStage.Upcoming -> {
                    drawCircle(
                        color = accent.copy(alpha = 0.7f),
                        radius = 5.5.dp.toPx(),
                        center = center,
                        style = Stroke(width = 1.6.dp.toPx()),
                    )
                }
            }
        }
        Column(
            modifier = Modifier.weight(1f).alpha(contentAlpha),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = leg.title(),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
            )
            val distance = formatDistance(leg.path.metres)
            val distanceLabel = if (leg.path.straightLine) "直线 $distance" else distance
            val train = leg.train
            Text(
                text =
                    if (train != null)
                        "${leg.from.name} → ${leg.to.name} · 往${train.direction} · ${train.stops}站"
                    else "${leg.from.name} → ${leg.to.name} · $distanceLabel",
                style = tabularStyle(MaterialTheme.typography.bodySmall),
                color = colors.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                StationBadge("${ceil(leg.estimatedMinutes(pace)).toInt()}分", accent)
                if (leg.renewAfter || leg.mode == TravelMode.Transfer) StationBadge("需换借", accent)
                if (leg.mode == TravelMode.Ride && leg.path.needsRenewal(timing)) StationBadge("超上限", colors.error)
            }
        }
        leg.mode.amapMode?.let { mode ->
            OutlinedButton(
                onClick = onNavigate,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "打开高德${mode.label}",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
internal fun TemporaryAvoidanceNotice(count: Int, onClear: () -> Unit) =
    AvoidanceNotice("已临时避开 $count 个站点", "恢复", onClear)

@Composable
internal fun PermanentAvoidanceNotice(count: Int, onManage: () -> Unit) =
    AvoidanceNotice("已长期避开 $count 个站点（疑似撤点）", "管理", onManage)

@Composable
private fun AvoidanceNotice(label: String, actionLabel: String, onAction: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = colors.secondaryContainer.copy(alpha = 0.65f),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                style = tabularStyle(MaterialTheme.typography.labelMedium),
                color = colors.onSecondaryContainer,
            )
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

internal fun formatDistance(metres: Double): String =
    if (metres >= 1000) String.format(Locale.ROOT, "%.1f 公里", metres / 1000)
    else "${metres.toInt()} 米"
