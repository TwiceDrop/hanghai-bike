package cn.hanghai.bike

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FocusedTripTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun switchingToAShorterTripDiscardsTheOutgoingLegIndex() {
        val stops = (0..5).map { Place(GeoPoint(120.30 + it * 0.001, 30.42), "站点 $it") }
        val legs = stops.zipWithNext { from, to ->
            JourneyLeg(from, to, TravelMode.Walk, RidePath(listOf(from.point, to.point), 100.0))
        }
        val station = Station("end", "还车点", "杭州", stops.last().point, null, false, "", "", false)
        val longTrip = Journey(stops.first(), stops.last(), station, legs)
        val shortTrip = longTrip.copy(destination = stops[2], legs = legs.take(2))
        val selectedTrip = mutableStateOf(longTrip)
        ui.runOnUiThread {
            ui.activity.setContent {
                val trip = selectedTrip.value
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    RouteCard(trip, openNavigation = {}, activeLeg = if (trip === longTrip) 4 else 0)
                }
            }
        }
        ui.onNodeWithText("第 5/5 段 · 步行").assertExists()
        ui.runOnIdle { selectedTrip.value = shortTrip }
        ui.onNodeWithText("第 1/2 段 · 步行").assertExists()
    }
}
