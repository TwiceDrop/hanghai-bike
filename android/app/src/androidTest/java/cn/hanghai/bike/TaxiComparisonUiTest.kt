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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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
        val selected = mutableStateOf<MixedOptionKey?>(null)
        results.plans[0] = base
        ui.runOnUiThread {
            ui.activity.setContent {
                MaterialTheme {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, 1.4f)) {
                        Column(
                            Modifier.widthIn(max = 330.dp).verticalScroll(rememberScrollState())
                        ) {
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
                                selected.value,
                                { selected.value = it.visualKey() },
                                { selected.value = null },
                                {},
                            )
                        }
                    }
                }
            }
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
        assertEquals(TaxiTemplate.Direct, selected.value?.template)
        ui.onNodeWithText("去高德打车").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("刷新估价").performScrollTo().performClick()
        ui.onNodeWithText("收起详情").performScrollTo().performClick()
        ui.onNodeWithText("去高德打车").assertDoesNotExist()
        ui.onNodeWithText("收起比价").performScrollTo().performClick()
        ui.onNodeWithText("查看比价").assertExists()
    }

    @Test
    fun homeCardSelectionUpdatesMapAndShowsTaxiTimeline() {
        ui.enterSampleTrip()
        ui.onNodeWithText("规划路线").performScrollTo().performClick()
        ui.waitUntil(180_000) {
            ui.onAllNodesWithContentDescription("直接打车 ·", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        val direct = ui.onNodeWithContentDescription("直接打车 ·", substring = true)
        direct.performScrollTo().assertIsDisplayed()
        capture("comparison")
        direct.performClick()
        ui.onNodeWithText("打车段示意").assertExists()
        ui.onNodeWithText("去高德打车").performScrollTo().assertIsDisplayed()
        capture("timeline")
        ui.onNodeWithText("收起详情").performScrollTo().performClick()
        ui.onNodeWithText("打车段示意").assertDoesNotExist()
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
