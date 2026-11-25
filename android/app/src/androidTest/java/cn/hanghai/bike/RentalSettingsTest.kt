package cn.hanghai.bike

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RentalSettingsTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun paceAndStyleStayPendingUntilSavedAndSurviveRecreation() {
        val settings = RentalSettings(ui.activity)
        val previous = settings.read()
        val pace = if (previous.pace == RidePace.Fast) RidePace.Relaxed else RidePace.Fast
        val style =
            if (previous.style == RideStyle.Standard) RideStyle.Greenway else RideStyle.Standard
        fun open() {
            val label = "换车上限 ${previous.rideLimitMinutes} 分钟"
            ui.waitUntil(120_000) {
                ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText(label).performScrollTo().performClick()
        }
        fun selectPreferences() {
            ui.onNodeWithText(pace.label).performScrollTo().performClick()
            ui.onNodeWithText(style.label).performScrollTo().performClick()
        }
        try {
            open()
            selectPreferences()
            ui.onNodeWithText("取消").performClick()
            assertEquals(previous, settings.read())
            open()
            selectPreferences()
            ui.onNodeWithText("保存").performClick()
            assertEquals(previous.copy(pace = pace, style = style), settings.read())
            ui.activityRule.scenario.recreate()
            open()
            ui.onNodeWithText(pace.label).assertIsSelected()
            ui.onNodeWithText(style.label).assertIsSelected()
        } finally {
            settings.save(previous)
        }
    }

    @Test
    fun saveReplansCurrentFareAndPersistsAcrossRecreation() {
        val settings = RentalSettings(ui.activity)
        val previous = settings.read()
        fun waitText(text: String) =
            ui.waitUntil(120_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        fun open(value: Int) {
            val label = "换车上限 $value 分钟"
            waitText(label)
            ui.onNodeWithText(label).performScrollTo().performClick()
        }
        try {
            ui.enterSampleTrip()
            ui.onNodeWithText("按价格排序").performScrollTo().performClick()
            val label = "轨道票价2 元，"
            ui.waitUntil(180_000) {
                ui.onAllNodesWithContentDescription(label, substring = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            val two = ui.onNodeWithContentDescription(label, substring = true)
            two.performSemanticsAction(SemanticsActions.OnClick)
            open(previous.rideLimitMinutes)
            ui.onNodeWithContentDescription("单次骑行上限").performSemanticsAction(
                SemanticsActions.SetProgress
            ) {
                it(30f)
            }
            ui.onNodeWithText("取消").performClick()
            assertEquals(previous, settings.read())
            open(previous.rideLimitMinutes)
            ui.onNodeWithContentDescription("单次骑行上限").performSemanticsAction(
                SemanticsActions.SetProgress
            ) {
                it(30f)
            }
            ui.onNodeWithContentDescription("增加一分钟").performClick()
            ui.onNodeWithText("单次骑行上限 31 分钟").assertExists()
            ui.onNodeWithText("保存").performClick()
            waitText("换车上限 31 分钟")
            assertEquals(31, settings.read().rideLimitMinutes)
            ui.waitUntil(180_000) {
                ui.onAllNodesWithText("轨道接驳 · 2 元", substring = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            ui.onNodeWithText("重选方案", substring = true).performScrollTo().performClick()
            two.assertIsSelected()
            ui.activityRule.scenario.recreate()
            waitText("换车上限 31 分钟")
        } finally {
            settings.save(previous)
        }
    }
}
