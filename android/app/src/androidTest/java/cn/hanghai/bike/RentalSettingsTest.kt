package cn.hanghai.bike

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
            waitText("2 元")
            ui.onNodeWithText("2 元").performScrollTo().performClick()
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
            ui.onNodeWithText("2 元").assertIsSelected()
            ui.activityRule.scenario.recreate()
            waitText("换车上限 31 分钟")
        } finally {
            settings.save(previous)
        }
    }
}
