package cn.hanghai.bike

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StationReportUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun onlyTheHangzhouStationSheetOffersReportingForItsOwnId() {
        val hz = Station("hz:101", "杭州东门", "杭州", GeoPoint(120.33, 30.30), "0101", true, "", "", false)
        val station = mutableStateOf(hz)
        var selected: Station? = null
        ui.runOnUiThread {
            ui.activity.setContent {
                StationPeekSheet(
                    place = station.value.asPlace(), station = station.value,
                    transferIds = emptySet(), permanentAvoided = emptySet(), hasTrip = false,
                    nearby = { _, _ -> emptyList() }, onInspect = {}, onSelect = { _, _ -> },
                    onTogglePermanent = {}, onAvoid = {}, onNavigate = {}, onReport = { selected = it }, onDismiss = {},
                )
            }
        }
        ui.onNodeWithText("纠错 / 搬迁 / 撤销").performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(hz, selected)
            station.value = hz.copy(id = "hn:100", city = "海宁")
        }
        ui.onNodeWithText("纠错 / 搬迁 / 撤销").assertDoesNotExist()
    }

    @Test fun mapHoldOpensOneRecoverableDraftWhileDragAndPinchLeaveTheFormClosed() {
        val drafts = StationReportDrafts(ui.activity)
        val previous = drafts.all().map { it.reportId }.toSet()
        try {
            ui.waitUntil(120_000) { ui.onAllNodesWithContentDescription("选择终点").fetchSemanticsNodes().isNotEmpty() }
            val map = ui.onNodeWithContentDescription("还车点地图，共", substring = true)
            ui.onNodeWithContentDescription("查看全部还车点").performClick()
            map.performTouchInput { swipe(center, center + Offset(24f, 0f), 200) }
            map.performTouchInput {
                down(0, centerLeft + Offset(width * .3f, 0f))
                down(1, centerRight - Offset(width * .3f, 0f))
                advanceEventTime(750)
                updatePointerTo(0, centerLeft + Offset(width * .2f, 0f))
                updatePointerTo(1, centerRight - Offset(width * .2f, 0f))
                move()
                up(1)
                up(0)
            }
            ui.onNodeWithText("上报未收录站点").assertDoesNotExist()
            map.performTouchInput { longClick(center) }
            ui.onNodeWithText("上报未收录站点").assertExists()
            ui.onNodeWithText("设为终点").assertDoesNotExist()
            ui.onNodeWithText("杭州站名或附近地标").performTextReplacement("东门上报草稿")
            val id = drafts.all().single { it.reportId !in previous }.reportId
            ui.activityRule.scenario.recreate()
            ui.waitUntil(120_000) { ui.onAllNodesWithText("东门上报草稿").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("保存并关闭").performScrollTo().performClick()
            ui.onNodeWithContentDescription("数据来源和使用说明").performClick()
            ui.onNodeWithText("站点上报草稿").performScrollTo().performClick()
            ui.onNodeWithText("新增 · 东门上报草稿").performClick()
            ui.onNodeWithText("东门上报草稿").assertExists()
            assertEquals(id, drafts.all().single { it.reportId !in previous }.reportId)
        } finally {
            drafts.all().filterNot { it.reportId in previous }.forEach { drafts.remove(it.reportId) }
        }
    }
}
