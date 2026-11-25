package cn.hanghai.bike

import android.app.Activity
import android.app.Instrumentation.ActivityMonitor
import android.app.Instrumentation.ActivityResult
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PerformanceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun homeCaptureRecordsJankAndExportsFromThePicker() {
        val info = "数据来源和使用说明"
        ui.waitUntil(120_000) {
            ui.onAllNodesWithContentDescription(info).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithContentDescription(info).performClick()
        ui.onNodeWithText("首页性能调试").performClick()
        ui.onNodeWithText("开始采集").performClick()
        val ctx = ui.activity.applicationContext
        val file = File(ctx.cacheDir, "export-test.csv").also { it.delete() }
        val inst = InstrumentationRegistry.getInstrumentation()
        val picker =
            object : ActivityMonitor() {
                override fun onStartActivity(intent: Intent): ActivityResult? =
                    if (intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "text/csv")
                        ActivityResult(Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
                    else null
            }
        inst.addMonitor(picker)
        try {
            repeat(3) { ui.onNodeWithContentDescription("放大地图").performClick() }
            ui.onNodeWithText("标记卡顿").performClick()
            ui.runOnUiThread {
                val view = ui.activity.window.decorView
                view.postOnAnimation {
                    SystemClock.sleep(80)
                    view.invalidate()
                }
            }
            ui.waitUntil(20_000) { HomePerformance.summary.contains("最慢帧") }
            ui.onNodeWithText("性能采集中").performClick()
            ui.onNodeWithText("停止采集").performClick()
            ui.waitUntil(15_000) { !HomePerformance.finishing }
            ui.onNodeWithText("导出 CSV").performClick()
            ui.waitUntil(15_000) { HomePerformance.status == "CSV 已导出" }
            val rows = file.readLines()
            val header = rows.first().trimStart('\uFEFF').split(',')
            val samples =
                rows.filter { it.startsWith("采样,") }.map { header.zip(it.split(',')).toMap() }
            assertTrue(rows.any { it.contains("手动标记卡顿 #1") })
            assertTrue(rows.any { it.contains("放大地图") })
            assertTrue(samples.any { it.getValue("超预算帧").toInt() > 0 })
            assertTrue(samples.any { (it["该帧预算ms"]?.toDoubleOrNull() ?: 0.0) > 0 })
            assertTrue(samples.any { (it["Java堆MiB"]?.toIntOrNull() ?: 0) > 0 })
            assertFalse(HomePerformance.recording)
        } finally {
            inst.removeMonitor(picker)
            ui.runOnUiThread { HomePerformance.stop() }
            file.delete()
        }
    }

    @Test
    fun differentBudgetsOverlapAndBoundedReport() {
        val sample = FrameSample()
        sample.add(10_000_000L, 8_333_333L, 0)
        sample.add(10_000_000L, 16_666_667L, 1)
        assertEquals(2, sample.count)
        assertEquals(1, sample.slow)
        assertEquals(10, sample.percentile95())
        val timeline = WorkTimeline()
        val map = timeline.begin(HomeWork.MapDraw, 10_000_000)
        val scroll = timeline.begin(HomeWork.Scroll, 20_000_000)
        timeline.end(map, 30_000_000)
        assertEquals("首页滚动 10.00ms | 地图绘制 5.00ms", timeline.overlap(25_000_000, 35_000_000))
        assertTrue(timeline.duringInteraction(25_000_000, 35_000_000))
        timeline.end(scroll, 40_000_000)
        assertTrue(timeline.duringInteraction(30_000_000, 40_000_000))
        assertFalse(timeline.duringInteraction(30_000_000, 50_000_000))
        assertFalse(timeline.duringInteraction(10_000_000, 20_000_000))
        assertEquals("", timeline.overlap(40_000_000, 50_000_000))
        val dir = File(ui.activity.cacheDir, "rotation-test")
        val data = PerformanceFiles(dir, 1)
        try {
            data.open("test-device")
            for (i in 1..3) data.row(mapOf("类型" to "事件", "说明" to "mark-$i"))
            val output = ByteArrayOutputStream()
            PerformanceFiles(dir).export(output)
            val text = output.toString("UTF-8")
            assertFalse("mark-1" in text)
            assertTrue(
                "test-device" in text && text.indexOf("mark-2") in 1 until text.indexOf("mark-3")
            )
        } finally {
            data.close()
            dir.deleteRecursively()
        }
    }
}
