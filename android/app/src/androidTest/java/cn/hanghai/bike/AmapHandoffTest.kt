package cn.hanghai.bike

import android.app.Activity
import android.app.Instrumentation.ActivityMonitor
import android.app.Instrumentation.ActivityResult
import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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

@RunWith(AndroidJUnit4::class)
class AmapHandoffTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun myLocationOpensAmapAndPastesOnlyTheOrigin() {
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
                ui.onAllNodesWithContentDescription("去高德搜我的位置").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithContentDescription("去高德搜我的位置").performScrollTo().performClick()
            val uri = outgoing.remove().data!!
            assertEquals("arroundpoi", uri.host)
            assertEquals("我的位置", uri.getQueryParameter("keywords"))
            assertNull(uri.getQueryParameter("lat"))
            assertNull(uri.getQueryParameter("lon"))
            val context = ui.activity
            ui.runOnUiThread {
                context
                    .getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(
                        android.content.ClipData.newPlainText(
                            "我的位置",
                            "【当前位置测试】 https://uri.amap.com/marker?position=120.39,30.44",
                        )
                    )
            }
            ui.onNodeWithText("粘贴为起点").assertIsDisplayed().performClick()
            ui.waitUntil(120_000) {
                ui.onAllNodesWithText("当前位置测试").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("海宁高铁西站附近").assertExists()
            ui.onNodeWithText("粘贴为起点").assertDoesNotExist()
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
        ui.onNodeWithText("收起表格").assertExists()
    }

    @Test
    fun importedShopCanSwitchHorizontalFareTabs() {
        fun waitText(text: String) {
            ui.waitUntil(120_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        }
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
        waitText("7 元")
        val zero = ui.onNodeWithText("0 元")
        val two = ui.onNodeWithText("2 元")
        val top = ui.onNodeWithText("7 元")
        zero.performScrollTo().assertIsSelected()
        val firstBounds = zero.getUnclippedBoundsInRoot()
        val secondBounds = two.getUnclippedBoundsInRoot()
        assertEquals(firstBounds.top, secondBounds.top)
        assertTrue(firstBounds.left < secondBounds.left)
        top.performScrollTo().performClick().assertIsSelected()
        ui.waitUntil(180_000) {
            ui.onAllNodesWithText("轨道接驳 · 7 元", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        zero.performScrollTo().performClick().assertIsSelected()
        ui.onNodeWithText("不坐轨道 ·", substring = true).assertExists()
        two.performScrollTo().performClick().assertIsSelected()
        ui.waitUntil(180_000) {
            ui.onAllNodesWithText("轨道接驳 · 2 元", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        top.performScrollTo().performClick().assertIsSelected()
        ui.onNodeWithText("轨道接驳 · 7 元", substring = true).assertExists()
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
        route.assertIsDisplayed().performClick().assertIsSelected()
        two.assertIsSelected()
        ui.onNodeWithText("收起表格").performScrollTo().performClick()
        assertTrue(visibleOrder().isEmpty())
        ui.onNodeWithText("展开表格").performClick()
        ui.onNodeWithText("按性价比排序").assertIsSelected()
        route.assertIsSelected()
    }

    @Test
    fun offCentrePinchKeepsTheHangzhouBubbleUnderTheFingers() {
        val map = ui.onNodeWithContentDescription("还车点地图，共 7946 个站，点数字放大")
        ui.waitUntil(120_000) {
            ui.onAllNodesWithText("规划并打开高德").fetchSemanticsNodes().isNotEmpty()
        }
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
    fun homeOpensFirstRideAndEachWalkingLeg() {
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
            ui.onNodeWithText(label).performScrollTo().performClick()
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
