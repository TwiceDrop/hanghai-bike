package cn.hanghai.bike

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlinx.coroutines.launch

@Composable
internal fun TaxiResultList(
    expanded: Boolean,
    onExpanded: (Boolean) -> Unit,
    options: List<MixedOption>,
    baseline: MixedOption?,
    order: TaxiOrder,
    onOrder: (TaxiOrder) -> Unit,
    onSettings: () -> Unit,
    pending: Boolean,
    message: String?,
    refresh: () -> Unit,
    canRefresh: Boolean,
    focus: RouteFocus?,
    onSelect: (MixedOption) -> Unit,
    onPage: (MixedOption) -> Unit,
    onRoad: (MixedOption, TaxiRoad) -> Unit,
    onOverview: () -> Unit,
    navigate: (JourneyLeg) -> Unit,
    journeyDetails: @Composable () -> Unit,
) {
    val longest = options.maxOfOrNull { it.minutes } ?: 0
    val renderCard: @Composable (MixedOption, Boolean, () -> Unit) -> Unit =
        { option, selected, click ->
            val legs = remember(option) { option.visualLegs() }
            ResultCard(
                option,
                legs,
                baseline,
                longest,
                selected,
                badge =
                    if (option == options.firstOrNull() && !option.unconnectedTaxi)
                        when (order) {
                            TaxiOrder.Balanced -> "省力推荐"
                            TaxiOrder.Money -> "最省钱"
                            TaxiOrder.Time -> "最快"
                        }
                    else null,
                close =
                    option.quote != null &&
                        options.any {
                            it !== option && it.quote != null && option.price.closeTo(it.price)
                        },
                onClick = click,
            )
        }

    AnimatedContent(
        targetState = focus,
        contentKey = { it != null },
        transitionSpec = {
            (fadeIn(tween(230)) + slideInVertically(tween(230)) { it / 8 }).togetherWith(
                fadeOut(tween(160)) + slideOutVertically(tween(190)) { -it / 8 }
            )
        },
        label = "routeComparison",
    ) { state ->
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (state == null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "骑行与打车对比",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    TextButton(onClick = { onExpanded(!expanded) }) {
                        Text(if (expanded) "收起比价" else "查看比价")
                    }
                }
                if (expanded) {
                    ResultControls(order, onOrder, onSettings)
                    if (pending) LinearProgressIndicator(Modifier.fillMaxWidth())
                    message?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (options.none { option -> option.taxi != null } && canRefresh)
                            TextButton(onClick = refresh) { Text("刷新估价") }
                    }
                    for (option in options) key(option.visualKey()) {
                        renderCard(option, false) { onSelect(option) }
                    }
                }
            } else {
                val ordered =
                    remember(state.order, options) {
                        val byKey = options.associateBy(MixedOption::visualKey)
                        focusOrder(state.order, byKey.keys.toList()).mapNotNull(byKey::get)
                    }
                if (ordered.isNotEmpty()) {
                    val steps = remember { BringIntoViewRequester() }
                    val scope = rememberCoroutineScope()
                    RouteFocusPager(
                        ordered,
                        state,
                        onPage,
                        { scope.launch { steps.bringIntoView() } },
                        onOverview,
                        renderCard,
                    )
                    val active = ordered.firstOrNull { it.visualKey() == state.selected }
                    AnimatedContent(
                        targetState = active,
                        contentKey = { it?.visualKey() },
                        transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(130)) },
                        modifier =
                            Modifier.bringIntoViewRequester(steps).testTag("focused-route-steps"),
                        label = "focusedRouteSteps",
                    ) { option ->
                        when {
                            option?.taxi != null ->
                                MixedRouteTimeline(
                                    option,
                                    remember(option) { option.visualLegs() },
                                    refresh,
                                    canRefresh,
                                    { onRoad(option, it) },
                                    navigate,
                                )
                            option != null -> journeyDetails()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ResultControls(order: TaxiOrder, change: (TaxiOrder) -> Unit, settings: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val pill = RoundedCornerShape(50)
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (choice in listOf(TaxiOrder.Balanced, TaxiOrder.Money, TaxiOrder.Time)) {
                val selected = choice == order
                Box(
                    Modifier.clip(pill)
                        .background(
                            if (selected) colors.primaryContainer else colors.surfaceContainer
                        )
                        .selectable(selected, role = Role.Tab, onClick = { change(choice) })
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        choice.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) colors.onPrimaryContainer else colors.onSurface,
                    )
                }
            }
        }
        FilledTonalIconButton(onClick = settings, shape = pill, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Default.Settings, contentDescription = "打车规划偏好")
        }
    }
}

private fun compactKm(metres: Double) = String.format(Locale.ROOT, "%.1fkm", metres / 1000)

@Composable
private fun ResultCard(
    option: MixedOption,
    legs: List<VisualLeg>,
    baseline: MixedOption?,
    longest: Int,
    selected: Boolean,
    badge: String?,
    close: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = isSystemInDarkTheme()
    val price = option.price
    val priceText = if (option.unconnectedTaxi) "暂无估价" else fareLabel(price)
    val durationText = if (option.unconnectedTaxi) "耗时待估" else "${option.minutes} 分钟"
    val kind =
        when {
            option.taxi != null -> option.template.title
            (option.journey?.fare ?: 0) > 0 -> "轨道接驳"
            option.rideMetres > 0 -> "纯步骑"
            else -> "步行"
        }
    Surface(
        onClick = onClick,
        modifier =
            Modifier.fillMaxWidth().semantics {
                contentDescription = "$kind · $durationText · $priceText"
            },
        shape = RoundedCornerShape(16.dp),
        color = if (selected) colors.secondaryContainer else colors.surface,
        border = BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        durationText,
                        style = tabularStyle(MaterialTheme.typography.titleLarge),
                        fontWeight = FontWeight.Bold,
                    )
                    if (badge != null)
                        ResultPill(badge, colors.primary, colors.primary.copy(alpha = .10f))
                }
                Column(horizontalAlignment = Alignment.End, modifier = Modifier.weight(.78f)) {
                    Text(
                        priceText,
                        textAlign = TextAlign.End,
                        style = tabularStyle(MaterialTheme.typography.titleMedium),
                        color = colors.primary,
                        fontWeight = FontWeight.Bold,
                    )
                    if (close)
                        Text(
                            "价格接近",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                }
            }
            RouteTimeBar(legs, if (option.unconnectedTaxi) 0 else option.minutes, longest, dark)
            val distances = buildList {
                if (option.rideMetres > 0) add("骑 ${compactKm(option.rideMetres)}")
                option.quote?.let { add("车 ${compactKm(it.metres.toDouble())}") }
                if (option.quote == null && option.walkMetres > 0)
                    add("走 ${compactKm(option.walkMetres)}")
            }
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    (listOf(kind) + distances).joinToString(" · "),
                    style = tabularStyle(MaterialTheme.typography.labelMedium),
                    color = colors.onSurfaceVariant,
                )
                val diff =
                    baseline
                        ?.takeIf { option.visualKey() != it.visualKey() && !option.unconnectedTaxi }
                        ?.let(option::relativeTo)
                if (diff != null)
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val cramped = maxWidth < 250.dp * LocalDensity.current.fontScale
                        Row(
                            if (cramped) Modifier.horizontalScroll(rememberScrollState())
                            else Modifier,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            fareDeltaLabel(diff.cents)?.let {
                                ResultDelta(it, diff.cents < 0, dark)
                            }
                            if (diff.minutesSaved != 0)
                                ResultDelta(
                                    "${if (diff.minutesSaved > 0) "省" else "多用"}${abs(diff.minutesSaved)}分",
                                    diff.minutesSaved > 0,
                                    dark,
                                )
                            if (abs(diff.metresSaved) >= 50)
                                ResultDelta(
                                    "${if (diff.metresSaved > 0) "少骑" else "多骑"}${compactKm(abs(diff.metresSaved))}",
                                    diff.metresSaved > 0,
                                    dark,
                                )
                        }
                    }
            }
        }
    }
}

@Composable
private fun ResultDelta(label: String, benefit: Boolean, dark: Boolean) {
    val accent = if (benefit) RouteMode.Bike.color(dark) else RouteMode.Taxi.color(dark)
    ResultPill(label, accent, accent.copy(alpha = .13f))
}

@Composable
private fun ResultPill(label: String, ink: Color, fill: Color) {
    Text(
        label,
        Modifier.background(fill, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 3.dp),
        color = ink,
        style = tabularStyle(MaterialTheme.typography.labelSmall),
        softWrap = false,
    )
}

@Composable
internal fun RouteTimeBar(legs: List<VisualLeg>, minutes: Int, longest: Int, dark: Boolean) {
    val segments = remember(legs) { routeBarSlices(legs) }
    val description = legs.map { it.mode.label }.distinct().joinToString("、")
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(
        Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)).semantics {
            contentDescription = "耗时分段 · $description"
        }
    ) {
        drawRect(track)
        val width = if (minutes > 0) size.width * routeBarLength(minutes, longest) else 0f
        var x = 0f
        for (segment in segments) {
            val span = width * segment.fraction
            drawRect(
                segment.mode.color(dark),
                topLeft = Offset(x, 0f),
                size = Size(span, size.height),
            )
            x += span
        }
    }
}

internal fun Modifier.routeAxis(
    mode: RouteMode,
    incoming: RouteMode?,
    dark: Boolean,
    surface: Color,
    current: Boolean = false,
) = drawBehind {
    val x = 10.dp.toPx()
    val y = 20.dp.toPx()
    val centre = Offset(x, minOf(y, size.height / 2))
    fun line(kind: RouteMode, start: Offset, end: Offset) {
        drawLine(
            kind.color(dark),
            start,
            end,
            2.5.dp.toPx(),
            pathEffect =
                if (kind == RouteMode.Walk)
                    PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
                else null,
        )
    }
    if (incoming != null) line(incoming, Offset(x, 0f), centre)
    line(mode, centre, Offset(x, size.height))
    if (current) drawCircle(mode.color(dark).copy(alpha = .22f), 9.dp.toPx(), centre)
    drawCircle(surface, 6.dp.toPx(), centre)
    drawCircle(mode.color(dark), 4.dp.toPx(), centre)
}

@Composable
private fun MixedRouteTimeline(
    option: MixedOption,
    legs: List<VisualLeg>,
    refresh: () -> Unit,
    canRefresh: Boolean,
    changeRoad: (TaxiRoad) -> Unit,
    navigate: (JourneyLeg) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val quote = option.quote
    val taxi = requireNotNull(option.taxi)
    val last = legs.last()
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerLow,
    ) {
        Column(Modifier.padding(14.dp)) {
            Text("${option.template.title} · 行程步骤", style = MaterialTheme.typography.titleMedium)
            legs.forEachIndexed { index, leg ->
                val journeyLeg = leg.journeyLeg
                val startRole =
                    when (leg.mode) {
                        RouteMode.Taxi -> "上车"
                        RouteMode.Bike -> "借车"
                        RouteMode.Rail -> "进站"
                        RouteMode.Walk -> if (index == 0) "起点" else "步行"
                    }
                val endRole =
                    when (leg.mode) {
                        RouteMode.Taxi -> "下车"
                        RouteMode.Bike -> "还车"
                        RouteMode.Rail -> "出站"
                        RouteMode.Walk -> if (index == legs.lastIndex) "终点" else "步行至"
                    }
                Column(
                    Modifier.fillMaxWidth()
                        .routeAxis(
                            leg.mode,
                            legs.getOrNull(index - 1)?.mode,
                            dark,
                            colors.surfaceContainerLow,
                        )
                        .padding(start = 28.dp, top = 10.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "$startRole · ${leg.from.name}",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    val distance = journeyLeg?.path?.metres ?: quote?.metres?.toDouble()
                    if (distance != null)
                        Text(
                            "${leg.mode.label} · ${ceil(leg.minutes).toInt()} 分钟 · ${formatDistance(distance)}",
                            style = tabularStyle(MaterialTheme.typography.labelMedium),
                            color = colors.onSurfaceVariant,
                        )
                    if (index < legs.lastIndex)
                        Text(
                            "$endRole · ${leg.to.name}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    if (leg.mode == RouteMode.Taxi) {
                        if (option.roads.size > 1) {
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()).selectableGroup(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                for (road in option.roads) {
                                    FilterChip(
                                        selected = road === option.road,
                                        onClick = { changeRoad(road) },
                                        label = {
                                            Text(
                                                "${road.drive.title} · ${fareLabel(road.quote.price)}",
                                                softWrap = false,
                                            )
                                        },
                                    )
                                }
                            }
                        }
                        Text(
                            quote?.basis?.label ?: "起终点无法接入同一条可行驶路线。虚线仅示意，不提供估价。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                        if (option.template == TaxiTemplate.RideFirst)
                            Text(
                                "按当前时段估算，建议还车前刷新。",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        if (quote != null)
                            Text(
                                "含约 5 分钟候车。上下车点和订单价请在高德确认。",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(
                                onClick = {
                                    Toast.makeText(
                                            context,
                                            openTaxi(context, taxi),
                                            Toast.LENGTH_LONG,
                                        )
                                        .show()
                                }
                            ) {
                                Text("去高德打车")
                            }
                            TextButton(onClick = refresh, enabled = canRefresh) { Text("刷新估价") }
                        }
                    } else if (journeyLeg != null) {
                        val navigation = journeyLeg.mode.amapMode
                        if (navigation != null)
                            TextButton(onClick = { navigate(journeyLeg) }) {
                                Text("打开高德${navigation.label}")
                            }
                    }
                }
            }
            val terminal = if (last.mode == RouteMode.Taxi) "下车 · ${last.to.name}" else last.to.name
            RouteTimelineEnd(terminal, last.mode, dark)
            if (option.estimatedAccess)
                Text(
                    "部分步骑接入为粗估，需现场确认。",
                    Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
        }
    }
}

@Composable
internal fun RouteTimelineEnd(
    name: String,
    mode: RouteMode,
    dark: Boolean,
    completed: Boolean = false,
) {
    val color = mode.color(dark)
    Text(
        if (completed) "✓ 终点 · $name" else "终点 · $name",
        Modifier.fillMaxWidth()
            .drawBehind {
                val x = 10.dp.toPx()
                val y = minOf(20.dp.toPx(), size.height / 2)
                drawLine(
                    color,
                    Offset(x, 0f),
                    Offset(x, y),
                    2.5.dp.toPx(),
                    pathEffect =
                        if (mode == RouteMode.Walk)
                            PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
                        else null,
                )
                drawCircle(color, 4.dp.toPx(), Offset(x, y))
            }
            .padding(start = 28.dp, top = 8.dp, bottom = 10.dp),
        style = MaterialTheme.typography.titleSmall,
    )
}
