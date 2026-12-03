package cn.hanghai.bike

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso.pressBack
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TaxiComparisonUiTest {
    @get:Rule val ui = homeUiRule()

    @Test
    fun openOfflineComparisonSortRefreshAndSeeHandoff() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val home = StationDataAccess.get(context).loadHome()
        val snapshot = home.stations.snapshots.value
        val data = home.forStations(snapshot)
        val a = snapshot.catalog.byId.getValue("hz:1773").asPlace()
        val b = snapshot.catalog.byId.getValue("hz:5453").asPlace()
        val base = data.planner.plan(a, b)
        val results = HomePlanResults(snapshot.revision) { snapshot.revision }
        val preferences = mutableStateOf(TaxiPreferences())
        val expanded = mutableStateOf(false)
        val focus = mutableStateOf<RouteFocus?>(null)
        results.plans[0] = base
        ui.runOnUiThread {
            ui.activity.setContent {
                MaterialTheme {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, 1.4f)) {
                        Column(
                            Modifier.widthIn(max = 330.dp).verticalScroll(rememberScrollState())
                        ) {
                            val options =
                                routeOptions(
                                    results.plans.values,
                                    results.taxiOptions.orEmpty(),
                                    preferences.value,
                                )
                            fun select(option: MixedOption) {
                                focus.value =
                                    RouteFocus(
                                        option.visualKey(),
                                        focus.value?.order ?: options.map(MixedOption::visualKey),
                                    )
                            }
                            TaxiComparison(
                                results,
                                data,
                                snapshot.revision,
                                a,
                                b,
                                RentalTiming(),
                                emptySet(),
                                preferences.value,
                                { preferences.value = preferences.value.copy(order = it) },
                                {},
                                expanded.value,
                                { expanded.value = it },
                                options,
                                focus.value,
                                ::select,
                                ::select,
                                { _, _ -> },
                                { focus.value = null },
                                {},
                                {},
                            )
                        }
                    }
                }
            }
        }
        ui.waitUntil(120_000) {
            ui.onAllNodesWithText("查看比价")
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        ui.onNodeWithText("查看比价").performClick()
        ui.waitUntil(120_000) {
            results.taxiOptions?.any { it.template == TaxiTemplate.RideFirst } == true
        }
        ui.onNodeWithContentDescription("打车规划偏好").assertIsDisplayed()
        ui.onNodeWithText("最省时").performScrollTo().performClick()
        ui.onNodeWithText("最省时").assertIsSelected()
        ui.onNodeWithText("去高德打车").assertDoesNotExist()
        ui.onNodeWithContentDescription("直接打车 ·", substring = true).performScrollTo().performClick()
        assertEquals(TaxiTemplate.Direct, focus.value?.selected?.template)
        ui.onNodeWithTag("focused-route-steps").assertExists()
        ui.onNodeWithText("去高德打车").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("刷新估价").performScrollTo().performClick()
        ui.onNodeWithText("全部方案").performScrollTo().performClick()
        ui.onNodeWithText("收起比价").performScrollTo().performClick()
        ui.onNodeWithText("查看比价").assertExists()
    }

    @Test
    fun overviewPagerSwipeMapDetailsAndBackFollowTheSameRoute() {
        ui.enterSampleTrip()
        ui.onNodeWithText("规划路线").performScrollTo().performClick()
        val direct = ui.onNodeWithContentDescription("直接打车 ·", substring = true)
        ui.waitUntil(180_000) {
            ui.onAllNodesWithContentDescription("直接打车 ·", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty() &&
                ui.onAllNodesWithContentDescription("纯步骑 ·", substring = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
        }
        val pager = ui.onNodeWithTag("route-focus-pager")
        pager.assertDoesNotExist()
        direct.performScrollTo().assertIsDisplayed()
        capture("overview")
        direct.performClick()

        val routeMap = ui.onNodeWithContentDescription("还车点地图，共", substring = true)
        val directMap =
            SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
                "地图路线 · 直接打车",
            )
        routeMap.assert(directMap)
        pager.performScrollTo().assertIsDisplayed()
        val primaryRoad = "打车道路 · 最快"
        val roadNote = ui.onNodeWithText("打车道路 ·", substring = true)
        ui.onNodeWithText(primaryRoad).assertExists()
        val note = roadNote.getUnclippedBoundsInRoot()
        val controls = ui.onNodeWithContentDescription("显示整条路线").getUnclippedBoundsInRoot()
        assertTrue(note.right < controls.left)
        capture("pager")
        val selectedDot = hasContentDescription("方案 ", substring = true) and isSelected()
        val label =
            ui.onNode(selectedDot)
                .fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription]
                .single()
        val page = label.substringAfter("方案 ").substringBefore("，").toInt()
        val neighbour = if (page > 1) page - 1 else page + 1
        fun dot(index: Int) = ui.onNodeWithContentDescription("方案 $index，", substring = true)
        fun swipePage(right: Boolean) {
            pager.performTouchInput {
                // Drag just over half a card and settle slowly, so the gesture is one page
                // even with different touch slop and fling timing on software emulators.
                val left = Offset(width * .17f, center.y)
                val rightEdge = Offset(width * .83f, center.y)
                swipe(
                    start = if (right) left else rightEdge,
                    end = if (right) rightEdge else left,
                    durationMillis = 580,
                )
            }
        }
        fun awaitPage(index: Int) {
            ui.waitUntil(45_000) {
                ui.onAllNodes(
                        hasContentDescription("方案 $index，", substring = true) and isSelected()
                    )
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            dot(index).assertIsSelected()
        }
        swipePage(right = page > 1)
        awaitPage(neighbour)
        routeMap.assert(!directMap)
        ui.onNodeWithText("直接打车 · 行程步骤").assertDoesNotExist()
        ui.onNodeWithTag("focused-route-steps").assertExists()

        // The reciprocal swipe returns to the same candidate and its orange route preview.
        swipePage(right = page <= 1)
        awaitPage(page)
        routeMap.assert(directMap)
        dot(neighbour).performScrollTo().performClick()
        dot(neighbour).assertIsSelected()
        routeMap.assert(!directMap)
        dot(page).performScrollTo().performClick()
        routeMap.assert(directMap)

        ui.onNodeWithText("直接打车 · 行程步骤").assertExists()
        ui.onNodeWithText("去高德打车").performScrollTo().assertIsDisplayed()
        val previousFare =
            direct
                .fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription]
                .single()
        val choices =
            ui.onAllNodes(
                    (hasText("里程较短 ·", substring = true) or hasText("备选道路", substring = true)) and
                        hasClickAction()
                )
                .fetchSemanticsNodes()
                .map {
                    it.config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text
                }
        val choice =
            choices.first { it.substringAfter(" · ") != previousFare.substringAfterLast(" · ") }
        val alternative = ui.onNode(hasText(choice) and hasClickAction())
        alternative.performScrollTo().performClick()
        alternative.assertIsSelected()
        routeMap.assert(directMap)
        ui.onNodeWithText("打车道路 · ${choice.substringBefore(" · ")}").assertExists()
        val currentFare =
            direct
                .fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription]
                .single()
        assertNotEquals(
            previousFare.substringAfterLast(" · "),
            currentFare.substringAfterLast(" · "),
        )
        assertTrue(currentFare.endsWith(choice.substringAfter(" · ")))
        capture("steps")
        ui.onNodeWithText("全部方案").performScrollTo().performClick()
        pager.assertDoesNotExist()
        direct.performScrollTo().performClick()
        pager.assertIsDisplayed()
        routeMap.assert(directMap)
        pressBack()
        pager.assertDoesNotExist()
        ui.onNodeWithContentDescription("打车规划偏好").performScrollTo().performClick()
        ui.onNodeWithText("高德 Web 服务 Key（可选）").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("取消").performScrollTo().performClick()
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureRouteUi") != "true") return
        ui.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(instrumentation.targetContext.cacheDir, "route-ui-$name.png").outputStream().use {
                check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            screenshot.recycle()
        }
    }
}
