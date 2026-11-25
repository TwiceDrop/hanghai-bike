package cn.hanghai.bike

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private enum class ComparisonField(
    val title: String,
    val width: Dp,
    val format: (Journey) -> String,
) {
    Fare("轨道票价", 72.dp, { "${it.fare} 元" }),
    Duration("全程用时", 92.dp, { (if (it.hasEstimates) "粗估 " else "约 ") + "${it.minutes} 分钟" }),
    Walk("步行距离", 78.dp, { formatDistance(it.walkMetres) }),
    Rail("乘坐轨道", 72.dp, { trip -> "${trip.legs.sumOf { it.train?.stops ?: 0 }} 站" }),
    Ride(
        "骑行距离",
        84.dp,
        { trip ->
            formatDistance(
                trip.legs.sumOf { if (it.mode == TravelMode.Ride) it.path.metres else 0.0 }
            )
        },
    ),
    Distance("全程距离", 84.dp, { formatDistance(it.metres) }),
    ReturnStation(
        "还车点",
        150.dp,
        { trip ->
            if (trip.legs.any { it.mode == TravelMode.Ride }) trip.returnStation.displayName
            else "—"
        },
    ),
}

@Composable
internal fun RouteComparison(
    plans: Map<Int, Journey>,
    sort: RouteSort,
    expanded: Boolean,
    selectedFare: Int?,
    pending: Boolean,
    onToggle: () -> Unit,
    onSort: (RouteSort) -> Unit,
    onSelect: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.65f)),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "方案对比",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                TextButton(onClick = onToggle) { Text(if (expanded) "收起表格" else "展开表格") }
            }
            Row(
                Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (order in RouteSort.entries) {
                    val active = order == sort
                    Box(
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (active) colors.primary else colors.surfaceContainerLow,
                                RoundedCornerShape(10.dp),
                            )
                            .selectable(
                                selected = active,
                                role = Role.Tab,
                                onClick = { onSort(order) },
                            )
                            .heightIn(min = 40.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            order.title,
                            color = if (active) colors.onPrimary else colors.onSurface,
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(220)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(200)) + fadeOut(tween(150)),
            ) {
                Column {
                    val ordered = remember(plans, sort) { sortedJourneys(plans.values, sort) }
                    val status =
                        when {
                            pending -> "正在计算方案…"
                            ordered.isEmpty() -> "暂无可比较的方案"
                            else -> "共 ${ordered.size} 个方案 · 横滑看更多，点一行选定并聚焦路线"
                        }
                    Text(
                        status,
                        Modifier.padding(vertical = 8.dp),
                        style = tabularStyle(MaterialTheme.typography.labelMedium),
                        color = colors.onSurfaceVariant,
                    )
                    if (ordered.isNotEmpty()) {
                        Column(
                            Modifier.horizontalScroll(rememberScrollState())
                                .width(
                                    ComparisonField.entries.fold(0.dp) { total, field ->
                                        total + field.width
                                    }
                                )
                                .selectableGroup()
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                for (field in ComparisonField.entries) Text(
                                    field.title,
                                    Modifier.width(field.width)
                                        .padding(horizontal = 6.dp, vertical = 8.dp),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            for (route in ordered) {
                                val values =
                                    remember(route) { ComparisonField.entries.map { it.format(route) } }
                                val active = route.fare == selectedFare
                                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.55f))
                                Row(
                                    Modifier.background(
                                            if (active) colors.primaryContainer else colors.surface
                                        )
                                        .selectable(
                                            selected = active,
                                            role = Role.RadioButton,
                                            onClick = { onSelect(route.fare) },
                                        )
                                        .semantics {
                                            contentDescription =
                                                ComparisonField.entries.zip(values).joinToString("，") {
                                                    (field, value) ->
                                                    field.title + value
                                                }
                                        }
                                        .heightIn(min = 44.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ComparisonField.entries.forEachIndexed { index, field ->
                                        Text(
                                            values[index],
                                            Modifier.width(field.width)
                                                .padding(6.dp)
                                                .clearAndSetSemantics {},
                                            color =
                                                if (active) colors.onPrimaryContainer
                                                else colors.onSurface,
                                            fontWeight =
                                                if (field == ComparisonField.Fare) FontWeight.SemiBold
                                                else FontWeight.Normal,
                                            style = tabularStyle(MaterialTheme.typography.bodyMedium),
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
