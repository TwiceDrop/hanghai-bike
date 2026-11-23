package cn.hanghai.bike

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImportedPlacePickerTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun previousImportsCanBeSelectedAndDeletedIndividually() {
        val prefs = ui.activity.getSharedPreferences("imported_places", Context.MODE_PRIVATE)
        val original = prefs.getString("places", null)
        val entries =
            List(9) { index ->
                Place(
                    GeoPoint(120.30 + index * 0.001, 30.42),
                    if (index < 2) "同名导入门店" else "测试保存地址 $index",
                )
            }
        val oldRows = JSONArray()
        entries.forEach { oldRows.put(JSONArray(listOf(it.name, it.point.lon, it.point.lat))) }
        prefs.edit().putString("places", oldRows.toString()).apply()
        fun open(label: String) {
            ui.onNodeWithContentDescription("选择$label").performScrollTo().performClick()
            ui.onNodeWithText("全部").assertIsSelected()
        }
        try {
            ui.waitUntil(120_000) {
                ui.onAllNodesWithContentDescription("选择起点").fetchSemanticsNodes().isNotEmpty()
            }
            open("起点")
            val field = ui.onNode(hasSetTextAction())
            field.performTextReplacement("同名")
            for (tab in listOf("全部", "杭州", "海宁")) {
                ui.onNodeWithText(tab).performClick()
                ui.onNodeWithText(entries.first().name).assertDoesNotExist()
            }
            ui.onNodeWithText("已导入").performClick()
            ui.onAllNodesWithText(entries.first().name).assertCountEquals(2)
            field.performTextReplacement("")
            val list = ui.onNode(hasScrollToIndexAction())
            val last = entries.last().name
            list.performScrollToNode(hasText(last))
            ui.onNodeWithText(last).performClick()

            open("终点")
            ui.onNodeWithText("已导入").performClick()
            ui.onAllNodesWithContentDescription("删除同名导入门店")[0].performClick()
            ui.onAllNodesWithText(entries.first().name).assertCountEquals(1)
            assertEquals(entries.drop(1), ImportedShops(ui.activity).all())
            ui.onNodeWithText(entries[1].name).performClick()
            ui.onNodeWithText(last).assertExists()
            ui.onNodeWithText(entries[1].name).assertExists()

            ui.activityRule.scenario.recreate()
            ui.waitUntil(120_000) { ui.onAllNodesWithText(last).fetchSemanticsNodes().isNotEmpty() }
            open("起点")
            ui.onNodeWithText("已导入").performClick()
            field.performTextReplacement("同名")
            ui.onAllNodesWithContentDescription("删除同名导入门店").assertCountEquals(1)
            ui.onNodeWithContentDescription("删除同名导入门店").performClick()
            ui.onNodeWithText("没有找到匹配的已导入地址").assertExists()
            assertEquals(entries.drop(2), ImportedShops(ui.activity).all())
        } finally {
            prefs.edit().putString("places", original).apply()
        }
    }
}
