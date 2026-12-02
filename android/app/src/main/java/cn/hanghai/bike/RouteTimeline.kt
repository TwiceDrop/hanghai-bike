package cn.hanghai.bike

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

internal enum class LegStage {
    Completed,
    Current,
    Upcoming,
}

internal fun JourneyLeg.estimatedMinutes(pace: RidePace): Double =
    when (mode) {
        TravelMode.Ride -> path.planningMetres() / pace.metresPerMinute
        TravelMode.Rail -> ((train?.seconds ?: 0) / 60.0).coerceAtLeast(1.0)
        TravelMode.Walk,
        TravelMode.Transfer -> path.planningMetres() / WALK_METRES_PER_MINUTE
    }.coerceAtLeast(0.5)

/** Normalized segment proportions for the overview strip, preserving a minimum visible slice. */
internal fun legProgressWeights(
    legs: List<JourneyLeg>,
    pace: RidePace,
    minShare: Float = 0.08f,
): List<Float> {
    return durationProgressWeights(legs.map { it.estimatedMinutes(pace) }, minShare)
}

internal fun durationProgressWeights(minutes: List<Double>, minShare: Float): List<Float> {
    if (minutes.isEmpty()) return emptyList()
    if (minutes.size == 1) return listOf(1f)
    val floor = minOf(minShare, 0.5f / minutes.size)
    val total = minutes.sum()
    if (total <= 0) return List(minutes.size) { 1f / minutes.size }
    val variable = 1f - floor * minutes.size
    return minutes.map { floor + variable * (it / total).toFloat() }
}

internal fun legStage(index: Int, focusIndex: Int?, completedLegs: Set<Int>): LegStage =
    when {
        index == focusIndex -> LegStage.Current
        index in completedLegs -> LegStage.Completed
        else -> LegStage.Upcoming
    }

internal fun stopStage(
    stopIndex: Int,
    focusIndex: Int?,
    completedLegs: Set<Int>,
    legCount: Int,
): LegStage {
    if (legCount == 0 || (focusIndex == null && completedLegs.size >= legCount)) {
        return LegStage.Completed
    }
    if (stopIndex == focusIndex) return LegStage.Current
    if (focusIndex != null && stopIndex > focusIndex) return LegStage.Upcoming
    val stepDone =
        if (stopIndex == 0) 0 in completedLegs
        else stopIndex <= legCount && (0 until stopIndex).all { it in completedLegs }
    return if (stepDone) LegStage.Completed else LegStage.Upcoming
}

internal fun legModeTag(leg: JourneyLeg): String =
    when (leg.mode) {
        TravelMode.Walk -> "步行"
        TravelMode.Transfer -> "换借"
        TravelMode.Ride -> if (leg.city.isNotBlank()) "${leg.city}骑行" else "骑行"
        TravelMode.Rail -> leg.train?.line ?: "轨道"
    }

internal fun legShortSpan(leg: JourneyLeg, pace: RidePace): String =
    when (leg.mode) {
        TravelMode.Rail -> "${leg.train?.stops ?: 0}站"
        TravelMode.Ride -> {
            val min =
                ceil(leg.path.planningMetres() / pace.metresPerMinute).toInt().coerceAtLeast(1)
            if (leg.path.straightLine) "粗估${min}分" else "${min}分"
        }
        TravelMode.Walk,
        TravelMode.Transfer -> {
            val min =
                ceil(leg.path.planningMetres() / WALK_METRES_PER_MINUTE).toInt().coerceAtLeast(1)
            "${min}分"
        }
    }

internal fun legAccentColor(leg: JourneyLeg, dark: Boolean): Color = leg.mode.routeMode.color(dark)

internal fun tabularStyle(base: TextStyle): TextStyle = base.copy(fontFeatureSettings = "tnum")

internal fun copyStationCode(context: Context, number: String) {
    context.getSystemService(ClipboardManager::class.java)?.let { clipboard ->
        clipboard.setPrimaryClip(ClipData.newPlainText("站号", number))
        Toast.makeText(context, "已复制站号", Toast.LENGTH_SHORT).show()
    }
}

@Composable
internal fun StationBadge(
    text: String,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val container = accent.copy(alpha = 0.12f)
    Surface(
        modifier =
            modifier.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = RoundedCornerShape(6.dp),
        color = container,
        border = BorderStroke(0.8.dp, accent.copy(alpha = 0.25f)),
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = tabularStyle(MaterialTheme.typography.labelSmall),
            color = accent,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun ActiveLegHeroCard(
    plan: Journey,
    focusIndex: Int?,
    catalogById: Map<String, Station>,
    transferIds: Set<String>,
    timerActive: Boolean,
    dark: Boolean,
    openNavigation: (JourneyLeg) -> Unit,
    onSelectLeg: (Int?) -> Unit,
    onCompleteLeg: (Int) -> Unit,
    onStartTimer: (Int) -> Unit,
    onRestartRelay: () -> Unit,
    onAvoidStation: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    AnimatedContent(
        targetState = focusIndex,
        transitionSpec = {
            val from = initialState
            val to = targetState
            when {
                from != null && to != null && to > from ->
                    (slideInHorizontally(tween(220)) { it / 5 } + fadeIn(tween(200))).togetherWith(
                        slideOutHorizontally(tween(180)) { -it / 5 } + fadeOut(tween(150))
                    )
                from != null && to != null && to < from ->
                    (slideInHorizontally(tween(220)) { -it / 5 } + fadeIn(tween(200))).togetherWith(
                        slideOutHorizontally(tween(180)) { it / 5 } + fadeOut(tween(150))
                    )
                else -> fadeIn(tween(200)).togetherWith(fadeOut(tween(160)))
            }.using(SizeTransform(clip = false))
        },
        label = "activeLegHero",
    ) { targetFocus ->
        if (targetFocus == null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = colors.primaryContainer.copy(alpha = if (dark) 0.35f else 0.5f),
                border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.28f)),
            ) {
                Row(
                    modifier =
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "本行程已全部完成",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "已完成全部 ${plan.legs.size} 段接力",
                            style = tabularStyle(MaterialTheme.typography.bodySmall),
                            color = colors.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onRestartRelay) { Text("重新开始") }
                }
            }
            return@AnimatedContent
        }

        val leg = plan.legs[targetFocus]
        val accent = legAccentColor(leg, dark)
        val prevLeg = plan.legs.getOrNull(targetFocus - 1)
        val borrowId =
            remember(leg, prevLeg, transferIds) {
                leg.from.stationId?.takeIf {
                    leg.mode == TravelMode.Ride && it !in transferIds && prevLeg?.renewAfter != true
                }
            }
        val renewalId =
            remember(leg, transferIds) {
                leg.to.stationId?.takeIf {
                    leg.mode == TravelMode.Ride && leg.renewAfter && it !in transferIds
                }
            }
        val returnId =
            remember(plan, transferIds) {
                plan.returnStation.id.takeIf {
                    plan.legs.any { it.mode == TravelMode.Ride } && it !in transferIds
                }
            }
        val hasRecovery = borrowId != null || renewalId != null || returnId != null
        var showRecovery by remember(plan, targetFocus) { mutableStateOf(false) }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = colors.surfaceContainerLow,
            border = BorderStroke(1.dp, accent.copy(alpha = 0.32f)),
        ) {
            Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                Box(modifier = Modifier.width(4.dp).fillMaxHeight().background(accent))
                Column(
                    modifier = Modifier.weight(1f).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        StationBadge(
                            text = "第 ${targetFocus + 1}/${plan.legs.size} 段 · ${legModeTag(leg)}",
                            accent = accent,
                        )
                        val minutes = ceil(leg.estimatedMinutes(plan.rentalTiming.pace)).toInt()
                        val estimate = if (leg.path.straightLine) "粗估" else ""
                        StationBadge(
                            text = "$estimate${minutes}分 · ${formatDistance(leg.path.metres)}",
                            accent = colors.onSurfaceVariant,
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            for ((prefix, place) in listOf("从" to leg.from, "→" to leg.to)) {
                                Text(
                                    "$prefix ${place.name}",
                                    style = tabularStyle(MaterialTheme.typography.titleMedium),
                                )
                                catalogById[place.stationId]
                                    ?.number
                                    ?.takeIf(String::isNotBlank)
                                    ?.let { number ->
                                        StationBadge(
                                            number,
                                            colors.onSurfaceVariant,
                                            onClick = { copyStationCode(context, number) },
                                        )
                                    }
                            }
                        }
                        leg.train?.let { train ->
                            StationBadge("往${train.direction}方向 · ${train.stops}站", accent)
                        }
                        if (leg.renewAfter) StationBadge("需换借", accent)
                        if (
                            leg.mode == TravelMode.Ride && leg.path.needsRenewal(plan.rentalTiming)
                        ) {
                            Text(
                                text =
                                    "本段预计超过设定的 ${plan.rentalTiming.rideLimitMinutes} 分钟，沿线未找到能在上限内到达的换车点。",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.error,
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (leg.mode.amapMode != null) {
                            Button(
                                onClick = {
                                    onSelectLeg(targetFocus)
                                    openNavigation(leg)
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors =
                                    ButtonDefaults.buttonColors(
                                        containerColor = accent,
                                        contentColor = colors.surface,
                                    ),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                Text("高德导航本段", fontWeight = FontWeight.SemiBold)
                            }
                        }
                        if (leg.mode == TravelMode.Ride && !timerActive) {
                            FilledTonalButton(
                                onClick = {
                                    onSelectLeg(targetFocus)
                                    onStartTimer(targetFocus)
                                },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text("开始免费计时")
                            }
                        }
                        OutlinedButton(
                            onClick = { onCompleteLeg(targetFocus) },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text("✓ 下一段")
                        }
                    }

                    if (hasRecovery) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = if (showRecovery) "收起换站选项 ▲" else "现场没车 / 没空位？换附近站 ▾",
                                modifier =
                                    Modifier.clip(RoundedCornerShape(6.dp))
                                        .clickable { showRecovery = !showRecovery }
                                        .padding(vertical = 2.dp),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                            )
                            AnimatedVisibility(
                                visible = showRecovery,
                                enter = expandVertically(tween(180)) + fadeIn(tween(160)),
                                exit = shrinkVertically(tween(160)) + fadeOut(tween(140)),
                            ) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    borrowId?.let { id ->
                                        OutlinedButton(
                                            onClick = { onAvoidStation(id) },
                                            shape = RoundedCornerShape(8.dp),
                                            contentPadding =
                                                PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        ) {
                                            Text(
                                                "借车没车？换附近站",
                                                style = MaterialTheme.typography.labelMedium,
                                            )
                                        }
                                    }
                                    renewalId?.let { id ->
                                        OutlinedButton(
                                            onClick = { onAvoidStation(id) },
                                            shape = RoundedCornerShape(8.dp),
                                            contentPadding =
                                                PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        ) {
                                            Text(
                                                "此处无法换车？换一点",
                                                style = MaterialTheme.typography.labelMedium,
                                            )
                                        }
                                    }
                                    returnId?.let { id ->
                                        OutlinedButton(
                                            onClick = { onAvoidStation(id) },
                                            shape = RoundedCornerShape(8.dp),
                                            contentPadding =
                                                PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        ) {
                                            Text(
                                                "没空位？换附近还车",
                                                style = MaterialTheme.typography.labelMedium,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
