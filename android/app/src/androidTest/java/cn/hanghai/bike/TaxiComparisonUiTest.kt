package cn.hanghai.bike

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TaxiComparisonUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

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
        results.plans[0] = base
        ui.runOnUiThread {
            ui.activity.setContent {
                MaterialTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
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
                            {},
                            {},
                        )
                    }
                }
            }
        }
        ui.onNodeWithText("查看比价").performClick()
        ui.waitUntil(120000) { results.taxiOptions?.isNotEmpty() == true }
        ui.onNodeWithText("最省时").performScrollTo().performClick()
        ui.onNodeWithText("最省时").assertIsSelected()
        ui.onAllNodesWithText("去高德打车").onFirst().performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("刷新估价").performScrollTo().performClick()
        ui.onNodeWithText("收起比价").performScrollTo().performClick()
        ui.onNodeWithText("查看比价").assertExists()
    }
}
