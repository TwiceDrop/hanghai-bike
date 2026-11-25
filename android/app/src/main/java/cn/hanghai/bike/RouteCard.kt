package cn.hanghai.bike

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
    fun nextRentalTarget(legs: List<JourneyLeg>, oldTarget: String?): String? {
        val focus = relayFocus(legs.size, activeLeg, completedLegs) ?: return oldTarget
        val targets =
            (focus until legs.size)
                .filter { it !in completedLegs && legs[it].mode == TravelMode.Ride }
                .map { legs[it].to.name }
        return targets.getOrNull(targets.indexOf(oldTarget) + 1) ?: oldTarget
    }

    fun complete(index: Int, count: Int): RelayProgress {
        if (index !in 0 until count) return this
        val done = completedLegs + index
        val next =
            (index + 1 until count).firstOrNull { it !in done } ?: relayFocus(count, null, done)
        return RelayProgress(next, done)
    }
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
    onSelectLeg: (Int?) -> Unit = {},
    onCompleteLeg: (Int) -> Unit = {},
    onStartTimer: (String?) -> Unit = {},
    onRestartRelay: () -> Unit = {},
    catalogById: Map<String, Station> = emptyMap(),
) {
    val dark = isSystemInDarkTheme()
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val focusIndex = relayFocus(plan.legs.size, activeLeg, completedLegs)
    val hasRide = plan.legs.any { it.mode == TravelMode.Ride }
    val rideMetres = plan.legs.sumOf { if (it.mode == TravelMode.Ride) it.path.metres else 0.0 }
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
                    Text(
                        text =
                            when {
                                plan.legs.isEmpty() -> "无需换乘移动"
                                plan.hasEstimates -> "部分接驳仅有直线距离，用时为粗估"
                                plan.fare > 0 ->
                                    "单程成人票 · 步行 ${plan.walkMetres.toInt()} 米 · 骑行 ${formatDistance(rideMetres)}"
                                else ->
                                    "全程 ${formatDistance(plan.metres)} · 步行约 ${plan.walkMetres.toInt()} 米"
                            },
                        style = tabularStyle(MaterialTheme.typography.bodySmall),
                        color = colors.onSurfaceVariant,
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

            if (plan.fare == 0 || hasRide) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(0.8.dp, colors.outlineVariant.copy(alpha = 0.6f)),
                ) {
                    Row(
                        modifier =
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "还车点 · ${plan.returnStation.displayName}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val addr =
                                listOf(plan.returnStation.city, plan.returnStation.address)
                                    .filter(String::isNotBlank)
                                    .joinToString(" · ")
                            if (addr.isNotBlank()) {
                                Text(
                                    text = addr,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                        if (hasRide) {
                            plan.returnStation.number?.takeIf(String::isNotBlank)?.let { code ->
                                StationBadge(
                                    text = "站号 $code",
                                    accent = summaryAccent,
                                    onClick = { copyStationCode(context, code) },
                                )
                            }
                        }
                    }
                }
            }

            if (plan.fare > 0) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "含约 7 分钟进出站及候车，每次轨交内换乘另计约 4 分钟。",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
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
                ActiveLegHeroCard(
                    plan = plan,
                    focusIndex = focusIndex,
                    catalogById = catalogById,
                    transferIds = transferIds,
                    timerActive = timerActive,
                    dark = dark,
                    openNavigation = openNavigation,
                    onSelectLeg = onSelectLeg,
                    onCompleteLeg = onCompleteLeg,
                    onStartTimer = onStartTimer,
                    onRestartRelay = onRestartRelay,
                    onAvoidStation = onAvoidStation,
                )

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
            val showRideBadge = leg.mode == TravelMode.Ride && !leg.path.straightLine
            val overLimit = leg.mode == TravelMode.Ride && leg.path.needsRenewal(timing)
            if (showRideBadge || leg.renewAfter || highlighted || overLimit) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (showRideBadge) {
                        val minutes = ceil(leg.path.metres / pace.metresPerMinute).toInt()
                        StationBadge(text = "约 $minutes 分", accent = accent)
                    }
                    if (leg.renewAfter) {
                        StationBadge(text = "需还车再借", accent = accent)
                    }
                    if (highlighted) {
                        StationBadge(text = "地图高亮", accent = accent)
                    }
                    if (overLimit) {
                        StationBadge(text = "超 ${timing.rideLimitMinutes} 分上限", accent = colors.error)
                    }
                }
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
internal fun TemporaryAvoidanceNotice(count: Int, onClear: () -> Unit) {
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
                text = "已临时避开 $count 个站点",
                modifier = Modifier.weight(1f),
                style = tabularStyle(MaterialTheme.typography.labelMedium),
                color = colors.onSecondaryContainer,
            )
            TextButton(onClick = onClear) { Text("恢复") }
        }
    }
}

internal fun formatDistance(metres: Double): String =
    if (metres >= 1000) String.format(Locale.ROOT, "%.1f 公里", metres / 1000)
    else "${metres.toInt()} 米"
