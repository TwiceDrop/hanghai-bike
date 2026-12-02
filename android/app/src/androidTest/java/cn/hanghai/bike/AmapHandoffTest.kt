package cn.hanghai.bike

import android.app.Activity
import android.app.Instrumentation.ActivityMonitor
import android.app.Instrumentation.ActivityResult
import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.LinkedBlockingQueue
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

internal fun AndroidComposeTestRule<*, MainActivity>.enterSampleTrip() {
    waitUntil(120_000) { onAllNodesWithText("去高德选终点").fetchSemanticsNodes().isNotEmpty() }
    val context = activity
    runOnUiThread {
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_SEND)
                .setType("text/plain")
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(
                    Intent.EXTRA_TEXT,
                    "https://uri.amap.com/navigation?coordinate=wgs84&from=120.2950,30.4244,保健路附近&to=120.3880,30.4428,海宁高铁西站附近",
                )
        )
    }
    waitUntil(120_000) { onAllNodesWithText("起点  保健路附近").fetchSemanticsNodes().isNotEmpty() }
    onNodeWithText("只更新地点").performScrollTo().performClick()
}

@RunWith(AndroidJUnit4::class)
class AmapHandoffTest {
    @get:Rule val ui = homeUiRule()

    @Test
    fun destinationOpensAmapAndAcceptsCopiedPlace() {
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
            ui.waitUntil(120_000) {
                ui.onAllNodesWithText("去高德选终点").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("请选择终点").assertExists()
            ui.onNodeWithText("我的位置").assertDoesNotExist()
            ui.onNodeWithText("轨道票价").assertDoesNotExist()
            ui.onNodeWithText("去高德选终点").performScrollTo().performClick()
            val uri = outgoing.remove().data!!
            assertEquals("rootmap", uri.host)
            assertNull(uri.getQueryParameter("keywords"))
            assertNull(uri.getQueryParameter("lat"))
            assertNull(uri.getQueryParameter("lon"))
            val context = ui.activity
            ui.runOnUiThread {
                context
                    .getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(
                        android.content.ClipData.newPlainText(
                            "高德终点",
                            "【目的地测试】 https://uri.amap.com/marker?position=120.39,30.44",
                        )
                    )
            }
            ui.onNodeWithText("粘贴为终点").assertIsDisplayed().performClick()
            ui.waitUntil(120_000) {
                ui.onAllNodesWithText("目的地测试").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("请选择终点").assertDoesNotExist()
            ui.onNodeWithText("粘贴为终点").assertDoesNotExist()
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test
    fun pastedRoutePlansBothEndpoints() {
        ui.waitUntil(120_000) { ui.onAllNodesWithText("粘贴高德分享").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("粘贴高德分享").performScrollTo().performClick()
        val ctx = ui.activity
        ui.runOnUiThread {
            val clipboard = ctx.getSystemService(android.content.ClipboardManager::class.java)
            clipboard.setPrimaryClip(
                android.content.ClipData.newPlainText(
                    "高德路线",
                    "https://uri.amap.com/navigation?from=120.30,30.42,Park&to=120.388,30.44,Cafe",
                )
            )
        }
        ui.onNodeWithText("粘贴剪贴板").performScrollTo().performClick()
        ui.onNodeWithText("起点  Park").assertExists()
        ui.onNodeWithText("终点  Cafe").assertExists()
        ui.onNodeWithText("确认并规划").performScrollTo().performClick()
        ui.onNodeWithText("Park").assertExists()
        ui.onNodeWithText("Cafe").assertExists()
        ui.onNodeWithText("收起比价").assertExists()
    }

    @Test
    fun importedShopCanSwitchComparisonRows() {
        fun waitText(text: String) {
            ui.waitUntil(120_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        }
        ui.enterSampleTrip()
        ui.onNodeWithText("票价明细").performScrollTo().performClick()
        waitText("按时间排序")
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
        waitText("选作终点")
        ui.onNodeWithText("选作终点").performClick()
        waitText("只更新地点")
        ui.onNodeWithText("只更新地点").performScrollTo().performClick()
        waitText("测试小吃铺")
        ui.onNodeWithText("轨道票价").assertDoesNotExist()
        val top = ui.onNodeWithContentDescription("轨道票价7 元，", substring = true)
        val rowPattern = Regex("""轨道票价(\d+) 元，全程用时(?:约|粗估) (\d+) 分钟""")
        val rows = ui.onAllNodesWithContentDescription("，全程用时", substring = true)
        fun visibleOrder() =
            rows
                .fetchSemanticsNodes()
                .sortedBy { it.positionInRoot.y }
                .map {
                    val label = it.config[SemanticsProperties.ContentDescription].single()
                    val (fare, minutes) = rowPattern.find(label)!!.destructured
                    fare.toInt() to minutes.toInt()
                }

        ui.onNodeWithText("展开表格").performScrollTo().assertExists()
        assertTrue(visibleOrder().isEmpty())
        ui.onNodeWithText("按时间排序").performScrollTo().performClick()
        ui.waitUntil(180_000) { rows.fetchSemanticsNodes().size == 7 }
        top.performSemanticsAction(SemanticsActions.OnClick)
        ui.waitForIdle()
        ui.onNodeWithText("轨道接驳 · 7 元", substring = true).assertExists()
        ui.onNodeWithText("按价格排序").assertDoesNotExist()
        ui.onNodeWithText("重选方案", substring = true).performScrollTo().performClick()
        top.assertIsSelected()
        val timed = visibleOrder()
        assertEquals(timed.sortedWith(compareBy({ it.second }, { it.first })), timed)
        for (sort in listOf(RouteSort.Price, RouteSort.Value)) {
            ui.onNodeWithText(sort.title).performScrollTo().performClick().assertIsSelected()
            val fares = visibleOrder().map { it.first }
            assertEquals(listOf(0, 2, 3, 4, 5, 6, 7), fares.sorted())
            if (sort == RouteSort.Price) assertEquals(fares.sorted(), fares)
            top.assertIsSelected()
        }
        val route = ui.onNodeWithContentDescription("轨道票价2 元，", substring = true)
        // The nearest scroll container is horizontal. Reveal the row by scrolling the page.
        repeat(5) {
            if (!route.isDisplayed())
                ui.onRoot().performTouchInput {
                    swipeUp(startY = height * .82f, endY = height * .52f, durationMillis = 500)
                }
        }
        route.assertIsDisplayed().performClick()
        ui.waitForIdle()
        ui.onNodeWithText("轨道接驳 · 2 元", substring = true).assertExists()
        ui.onNodeWithText("按性价比排序").assertDoesNotExist()
        ui.onNodeWithText("重选方案", substring = true).performScrollTo().performClick()
        ui.onNodeWithText("收起表格").performScrollTo().performClick()
        assertTrue(visibleOrder().isEmpty())
        ui.onNodeWithText("重选方案", substring = true).performScrollTo().performClick()
        ui.onNodeWithText("按性价比排序").assertIsSelected()
        route.assertIsSelected()
    }

    @Test
    fun offCentrePinchKeepsTheHangzhouBubbleUnderTheFingers() {
        val map = ui.onNodeWithContentDescription("还车点地图，共 7946 个站，点数字放大")
        ui.waitUntil(120_000) { ui.onAllNodesWithText("规划路线").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("查看全部还车点").performClick()
        repeat(6) { ui.onNodeWithContentDescription("缩小地图").performClick() }
        map.performTouchInput { swipe(center, center + Offset(width * .18f, 0f), 300) }
        fun greenCentre(): Offset {
            val bitmap = map.captureToImage().asAndroidBitmap()
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            var xSum = 0L
            var ySum = 0L
            var count = 0
            for (y in h / 4 until 3 * h / 4) for (x in w / 3 until 9 * w / 10) {
                if (pixels[y * w + x] == HangzhouGreen.toArgb()) {
                    xSum += x
                    ySum += y
                    count++
                }
            }
            assertTrue("Hangzhou bubble was not visible", count > 100)
            return Offset(xSum.toFloat() / count, ySum.toFloat() / count)
        }
        val start = greenCentre()
        map.performTouchInput {
            val radius = height * .15f
            down(0, start - Offset(0f, radius))
            down(1, start + Offset(0f, radius))
            for (i in 1..8) {
                val span = Offset(0f, radius * (1 + i / 16f))
                updatePointerTo(0, start - span)
                updatePointerTo(1, start + span)
                move()
            }
            up(1)
            up(0)
        }
        ui.waitForIdle()
        val drift = (greenCentre() - start).getDistance()
        assertTrue("Off-centre pinch moved the bubble by $drift px", drift < 3)
    }

    @Test
    fun plannedJourneyOffersNavigationOnlyOnIndividualLegs() {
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
            ui.enterSampleTrip()
            val label = "规划路线"
            ui.waitUntil(timeoutMillis = 120_000) {
                ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithContentDescription("还车点地图，共 7946 个站，点数字放大").assertIsDisplayed()
            ui.onNodeWithContentDescription("放大地图").performClick()
            ui.onNodeWithContentDescription("查看全部还车点").performClick()
            ui.onNodeWithText(label).performScrollTo().performClick()
            ui.waitUntil(180_000) {
                ui.onAllNodesWithContentDescription("纯步骑 ·", substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithContentDescription("纯步骑 ·", substring = true).performScrollTo().performClick()
            ui.onNodeWithText("详情与步骤").performScrollTo().performClick()
            ui.waitUntil(180_000) {
                ui.onAllNodesWithText("打开高德骑行").fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(outgoing.isEmpty())
            ui.onNodeWithText(label).assertDoesNotExist()
            ui.onNodeWithText("打开首段高德骑行").assertDoesNotExist()
            ui.onAllNodesWithText("打开高德骑行")[0].performScrollTo().performClick()
            ui.waitUntil(timeoutMillis = 180_000) { outgoing.isNotEmpty() }
            val uri = outgoing.remove().data
            assertEquals("保健路南", uri!!.getQueryParameter("sname"))
            assertEquals("南大街南", uri.getQueryParameter("dname"))
            assertEquals("3", uri.getQueryParameter("t"))
            val walkButtons = ui.onAllNodesWithText("打开高德步行")
            assertEquals(3, walkButtons.fetchSemanticsNodes().size)
            for (index in 0..2) {
                walkButtons[index].performScrollTo().performClick()
                ui.waitUntil(30_000) { outgoing.isNotEmpty() }
                val intent = outgoing.remove()
                val walk = intent.data!!
                assertEquals("com.autonavi.minimap", intent.`package`)
                assertEquals("2", walk.getQueryParameter("t"))
                assertNull(walk.getQueryParameter("rideType"))
                when (index) {
                    0 -> {
                        assertEquals("保健路附近", walk.getQueryParameter("sname"))
                        assertEquals("保健路南", walk.getQueryParameter("dname"))
                    }
                    1 -> {
                        assertEquals("南大街南", walk.getQueryParameter("sname"))
                        assertEquals("南大街南（海宁侧）", walk.getQueryParameter("dname"))
                    }
                    2 -> assertEquals("海宁高铁西站附近", walk.getQueryParameter("dname"))
                }
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }
}
