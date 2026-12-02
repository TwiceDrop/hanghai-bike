package cn.hanghai.bike

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal data class RouteFocus(
    val selected: MixedOptionKey,
    val order: List<MixedOptionKey>,
    val details: Boolean = false,
)

internal fun routeOptions(
    plans: Collection<Journey>,
    taxi: List<MixedOption>,
    preferences: TaxiPreferences,
): List<MixedOption> =
    rankedMixed(
            plans.map { MixedOption(TaxiTemplate.Baseline, it) } + taxi,
            preferences.order,
            preferences.verifiedOnly,
        )
        .distinctBy(MixedOption::visualKey)

internal fun focusOrder(original: List<MixedOptionKey>, current: List<MixedOptionKey>) =
    original + current.filterNot { it in original }

@Composable
internal fun RouteFocusPager(
    options: List<MixedOption>,
    focus: RouteFocus,
    onPage: (MixedOption) -> Unit,
    onDetails: () -> Unit,
    onOverview: () -> Unit,
    card: @Composable (MixedOption, Boolean, () -> Unit) -> Unit,
) {
    val keys = remember(options) { options.map(MixedOption::visualKey) }
    val pages by
        rememberUpdatedState(
            remember(focus.order, options) {
                // Lazy layout keys must fit in a Bundle. IDs in this append-only order stay stable
                // even when candidate prices change or other fares finish calculating.
                val ids =
                    focusOrder(focus.order, keys).withIndex().associate { it.value to it.index }
                options.map { ids.getValue(it.visualKey()) to it }
            }
        )
    val initial = keys.indexOf(focus.selected).coerceAtLeast(0)
    val pager = rememberPagerState(initialPage = initial) { pages.size }
    // Read the count, keys, and contents from the same snapshot. Compose's lazy item
    // provider can use an older lambda while it observes a newer count.
    val pageKey: (Int) -> Any = remember {
        { index -> pages.getOrNull(index)?.first ?: (Int.MIN_VALUE + index) }
    }
    val scope = rememberCoroutineScope()
    val updatePage by rememberUpdatedState(onPage)
    val selection by rememberUpdatedState(focus.selected)
    val colors = MaterialTheme.colorScheme
    var previousKeys by remember(pager) { mutableStateOf(keys) }

    LaunchedEffect(pager, keys) {
        // A quote refresh can re-rank a candidate, and a planner can finish more fares while
        // browsing. Keep the same option centered when the set of available keys changes.
        val selectedIndex = keys.indexOf(selection)
        if (selectedIndex < 0) return@LaunchedEffect
        if (
            selectedIndex != previousKeys.indexOf(selection) && pager.settledPage != selectedIndex
        ) {
            pager.scrollToPage(selectedIndex)
        }
        previousKeys = keys
        snapshotFlow { pager.settledPage }
            .collect { page ->
                pages
                    .getOrNull(page)
                    ?.second
                    ?.takeUnless { it.visualKey() == selection }
                    ?.let(updatePage)
            }
    }

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onOverview) { Text("全部方案") }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onDetails) { Text(if (focus.details) "收起步骤" else "详情与步骤") }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        HorizontalPager(
            state = pager,
            contentPadding = PaddingValues(horizontal = maxWidth * .05f),
            pageSpacing = 6.dp,
            key = pageKey,
            verticalAlignment = Alignment.Top,
            modifier = Modifier.testTag("route-focus-pager"),
        ) { page ->
            val option = pages.getOrNull(page)?.second ?: return@HorizontalPager
            val selected = option.visualKey() == focus.selected
            card(option, selected) {
                if (selected) onDetails() else scope.launch { pager.animateScrollToPage(page) }
            }
        }
    }

    // The touch targets stay larger than the dots. Crowded sets can scroll independently.
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val indicators = rememberScrollState()
        BoxWithConstraints {
            val dotTarget = 32.dp
            val density = androidx.compose.ui.platform.LocalDensity.current
            val viewport = maxWidth
            LaunchedEffect(pager.settledPage, keys.size, viewport) {
                val selectedCenter =
                    with(density) {
                        (dotTarget * (pager.settledPage + .5f) - viewport / 2).roundToPx()
                    }
                indicators.animateScrollTo(selectedCenter.coerceAtLeast(0))
            }
            Row(Modifier.horizontalScroll(indicators).selectableGroup()) {
                for (page in options.indices) {
                    val selected = page == pager.settledPage
                    Box(
                        Modifier.size(width = dotTarget, height = 40.dp)
                            .selectable(
                                selected = selected,
                                role = Role.Tab,
                                onClick = { scope.launch { pager.animateScrollToPage(page) } },
                            )
                            .semantics { contentDescription = "方案 ${page + 1}，共 ${keys.size} 个" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(if (selected) 9.dp else 6.dp)
                                .background(
                                    if (selected) colors.primary else colors.outline,
                                    CircleShape,
                                )
                        )
                    }
                }
            }
        }
    }
}
