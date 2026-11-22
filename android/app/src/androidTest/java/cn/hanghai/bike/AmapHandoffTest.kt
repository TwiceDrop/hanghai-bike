package cn.hanghai.bike

import android.app.Activity
import android.app.Instrumentation.ActivityMonitor
import android.app.Instrumentation.ActivityResult
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.LinkedBlockingQueue
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AmapHandoffTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun importedShopReturnsToEndpointAndBudgetShowsComparisons() {
        val ctx = ui.activity
        val send =
            Intent(ctx, MainActivity::class.java)
                .setAction(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(
                    Intent.EXTRA_TEXT,
                    "【测试小吃铺】 https://uri.amap.com/marker?position=120.39,30.44",
                )
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        ui.runOnUiThread { ctx.startActivity(send) }
        fun waitText(text: String) {
            ui.waitUntil(120_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        }
        waitText("选作终点")
        ui.onNodeWithText("选作终点").performClick()
        waitText("使用测试小吃铺")
        ui.onNodeWithText("使用测试小吃铺").performClick()
        waitText("测试小吃铺")
        ui.onNodeWithText("轨道预算 · 0 元（仅骑行）").performScrollTo().performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("4")
        ui.onNodeWithText("确定").performClick()
        ui.onNodeWithText("比较骑行与轨道方案").performScrollTo().performClick()
        waitText("比较方案")
        ui.onNodeWithText("比较方案").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun planningButtonOpensFirstRideDirectly() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val outgoing = LinkedBlockingQueue<Intent>()
        val monitor =
            object : ActivityMonitor() {
                override fun onStartActivity(intent: Intent): ActivityResult? {
                    if (intent.`package` != "com.autonavi.minimap") return null
                    outgoing.add(Intent(intent))
                    return ActivityResult(Activity.RESULT_OK, null)
                }
            }
        instrumentation.addMonitor(monitor)
        try {
            val label = "规划并打开高德"
            ui.waitUntil(timeoutMillis = 120_000) {
                ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithContentDescription("还车点地图，共 7946 个站，点数字放大").assertIsDisplayed()
            ui.onNodeWithContentDescription("放大地图").performClick()
            ui.onNodeWithContentDescription("查看全部还车点").performClick()
            ui.onNodeWithText(label).performClick()
            ui.waitUntil(timeoutMillis = 180_000) { outgoing.isNotEmpty() }
            val uri = outgoing.remove().data
            assertEquals("保健路南", uri!!.getQueryParameter("sname"))
            assertEquals("南大街南", uri.getQueryParameter("dname"))
            assertEquals("3", uri.getQueryParameter("t"))
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }
}
