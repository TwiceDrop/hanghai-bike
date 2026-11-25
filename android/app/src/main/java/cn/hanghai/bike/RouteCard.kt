package cn.hanghai.bike

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.ceil

@Composable
internal fun RouteCard(plan: Journey, openNavigation: (JourneyLeg) -> Unit) =
    RouteCard(plan, openNavigation, avoidedCount = 0)

@Composable
internal fun RouteCard(
    plan: Journey,
    openNavigation: (JourneyLeg) -> Unit,
    avoidedCount: Int = 0,
    transferIds: Set<String> = emptySet(),
    onAvoidStation: (String) -> Unit = {},
    onClearAvoided: () -> Unit = {},
) {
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
                    val hasRide = plan.legs.any { it.mode == TravelMode.Ride }
                    if (plan.fare == 0 || hasRide) {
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
                        if (hasRide && plan.returnStation.id !in transferIds) {
                            plan.returnStation.number?.takeIf(String::isNotBlank)?.let {
                                Text("站号 $it")
                            }
                            TextButton(onClick = { onAvoidStation(plan.returnStation.id) }) {
                                Text("没空位？换附近还车")
                            }
                        }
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
                    if (avoidedCount > 0) TemporaryAvoidanceNotice(avoidedCount, onClearAvoided)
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
                            val borrowId = leg.from.stationId
                            if (
                                borrowId != null &&
                                    borrowId !in transferIds &&
                                    plan.legs.getOrNull(index - 1)?.renewAfter != true
                            ) {
                                TextButton(onClick = { onAvoidStation(borrowId) }) {
                                    Text("借车没车？换附近站")
                                }
                            }
                            if (!leg.path.straightLine) {
                                val minutes =
                                    ceil(leg.path.metres / plan.rentalTiming.pace.metresPerMinute)
                                        .toInt()
                                Text("预计骑行 $minutes 分钟")
                            }
                            if (leg.renewAfter) Text("在此先完成还车，再借车开始下一段。")
                            val renewalId = leg.to.stationId
                            if (leg.renewAfter && renewalId != null && renewalId !in transferIds) {
                                TextButton(onClick = { onAvoidStation(renewalId) }) {
                                    Text("此处无法换车？换一点")
                                }
                            }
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

@Composable
internal fun TemporaryAvoidanceNotice(count: Int, onClear: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("已临时避开 $count 个站点", Modifier.weight(1f))
        TextButton(onClick = onClear) { Text("恢复") }
    }
}

internal fun formatDistance(metres: Double): String =
    if (metres >= 1000) String.format(Locale.ROOT, "%.1f 公里", metres / 1000)
    else "${metres.toInt()} 米"
