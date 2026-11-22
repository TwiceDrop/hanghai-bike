package cn.hanghai.bike

import android.app.Activity
import android.app.Instrumentation.ActivityMonitor
import android.app.Instrumentation.ActivityResult
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
