package cn.hanghai.bike

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.Date
import kotlin.math.roundToLong

private val columns =
    listOf(
        "类型",
        "距开始ms",
        "说明",
        "刷新率Hz",
        "绘制帧",
        "超预算帧",
        "回调漏报",
        "首帧",
        "交互帧间隔数",
        "交互绘制FPS",
        "交互最长间隔ms",
        "P95耗时ms",
        "最慢帧开始ms",
        "最慢帧ms",
        "该帧预算ms",
        "重叠操作",
        "耗时最长阶段",
    ) + frameStages.keys.map { "${it}ms" } + listOf("Java堆MiB", "原生堆MiB", "累计GC", "温控级别")

private fun csv(values: Map<String, Any?>): String =
    columns.joinToString(",") { key ->
        val field = values[key]?.toString().orEmpty()
        if (field.any { it in ",\n\r\"" }) "\"" + field.replace("\"", "\"\"") + "\"" else field
    }

internal class PerformanceFiles(val dir: File, private val limit: Long = 2L * 1024 * 1024) {
    private val current = File(dir, "current.csv")
    private val previous = File(dir, "previous.csv")
    private val device = File(dir, "device.csv")

    private var writer: java.io.BufferedWriter? = null

    fun close() {
        writer?.close()
        writer = null
    }

    fun open(description: String) {
        if (!dir.mkdirs() && !dir.isDirectory) throw IOException("无法创建采集目录")
        device.writeText(csv(mapOf("类型" to "设备", "距开始ms" to 0, "说明" to description)) + "\n")
    }

    fun row(values: Map<String, Any?>) {
        if (current.length() >= limit) {
            close()
            if (previous.exists() && !previous.delete()) throw IOException("无法整理旧记录")
            if (!current.renameTo(previous)) throw IOException("无法轮换采集文件")
        }
        val out =
            writer ?: java.io.FileOutputStream(current, true).bufferedWriter().also { writer = it }
        out.write(csv(values))
        out.newLine()
        out.flush()
    }

    fun export(output: OutputStream) {
        output.write(("\uFEFF" + columns.joinToString(",") + "\n").toByteArray())
        for (file in listOf(device, previous, current)) if (file.isFile)
            file.inputStream().use { it.copyTo(output) }
    }
}

// UI controls are main-thread only. Frame metrics, memory sampling and disk use a worker.
internal object HomePerformance {
    private val main = Handler(Looper.getMainLooper())
    private var window: Window? = null
    private var session: Capture? = null
    @Volatile
    var timeline: WorkTimeline? = null
        private set

    var recording by mutableStateOf(false)
        private set

    var finishing by mutableStateOf(false)
        private set

    var status by mutableStateOf("")
        private set

    var summary by mutableStateOf("")
        private set

    var marks by mutableStateOf(0)
        private set

    var exporting by mutableStateOf(false)
        private set

    private fun root(context: Context) = File(context.filesDir, "home-performance")

    private fun latest(context: Context) =
        root(context).listFiles()?.filter { File(it, "device.csv").isFile }?.maxByOrNull { it.name }

    fun hasReport(context: Context) = latest(context) != null

    fun attach(value: Window) {
        if (window === value) {
            session?.attach(value)
            return
        }
        window?.let { detach(it) }
        window = value
        session?.attach(value)
    }

    fun windowReady(value: Window) {
        if (window === value) session?.attach(value)
    }

    fun detach(value: Window) {
        if (window !== value) return
        session?.detach()
        window = null
    }

    fun start(context: Context) {
        if (session != null || finishing || exporting) return
        val capture = Capture(context.applicationContext, root(context))
        session = capture
        timeline = capture.timeline
        recording = true
        summary = ""
        marks = 0
        status = ""
        capture.open()
        window?.let(capture::attach)
    }

    fun event(label: String) {
        session?.event(label)
    }

    fun mark() {
        if (!recording) return
        marks++
        event("手动标记卡顿 #$marks")
    }

    fun stop() {
        val old = session ?: return
        timeline = null
        recording = false
        finishing = true
        session = null
        old.detach()
        old.close()
    }

    suspend fun export(context: Context, uri: android.net.Uri) {
        if (recording || finishing || exporting) return
        exporting = true
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val dir = latest(context) ?: throw IOException("找不到采集记录")
                val stream =
                    context.contentResolver.openOutputStream(uri, "wt")
                        ?: throw IOException("无法写入文件")
                stream.use { PerformanceFiles(dir).export(it) }
            }
            status = "CSV 已导出"
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            status = "导出失败，可重新选择保存位置"
        } finally {
            exporting = false
        }
    }

    private class Capture(val context: Context, val root: File) {
        val timeline = WorkTimeline()
        private val started = System.nanoTime()
        private val wall = System.currentTimeMillis()
        private val files = PerformanceFiles(File(root, wall.toString() + "-" + started))
        private val thread = HandlerThread("首页帧采集").apply { start() }
        private val worker = Handler(thread.looper)
        private val displays: DisplayManager? = context.getSystemService(DisplayManager::class.java)
        private val power: PowerManager? = context.getSystemService(PowerManager::class.java)
        private var binding: Binding? = null
        private var hz = 60f
        private var failed = false
        private var sample = FrameSample()
        private var first = 0
        private var total = 0L
        private var slow = 0L
        private var longest = 0L
        private var worstDescription = ""

        private fun elapsed(at: Long) = (at - started) / 1_000_000

        private fun write(block: () -> Unit) {
            if (failed) return
            try {
                block()
            } catch (e: IOException) {
                failed = true
                main.post {
                    if (session === this) stop()
                    status = "采集写入失败，请检查剩余空间"
                }
            }
        }

        fun open() =
            worker.post {
                write {
                    val version =
                        context.packageManager.getPackageInfo(context.packageName, 0).versionName
                    files.open(
                        "${Date(wall)} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.SDK_INT} · 杭海骑行 $version"
                    )
                    root.listFiles()?.filter { it != files.dir }?.forEach { it.deleteRecursively() }
                }
            }

        fun event(label: String) {
            val at = System.nanoTime()
            worker.post {
                write { files.row(mapOf("类型" to "事件", "距开始ms" to elapsed(at), "说明" to label)) }
            }
        }

        private val tick =
            object : Runnable {
                override fun run() {
                    flush()
                    worker.postDelayed(this, 1000)
                }
            }

        // Removing a window invalidates queued callbacks, including across rotation.
        private inner class Binding(val target: Window, val id: Int) :
            Window.OnFrameMetricsAvailableListener, DisplayManager.DisplayListener {
            @Volatile var active = true
            private var lastFrame = 0L

            fun updateRate() {
                val rate = displays?.getDisplay(id)?.refreshRate ?: return
                if (rate > 0 && hz != rate) {
                    hz = rate
                    event("系统刷新率更新为 ${rate} Hz")
                }
            }

            override fun onDisplayChanged(displayId: Int) {
                if (active && displayId == id) updateRate()
            }

            override fun onDisplayAdded(displayId: Int) {}

            override fun onDisplayRemoved(displayId: Int) {}

            override fun onFrameMetricsAvailable(window: Window, f: FrameMetrics, dropped: Int) {
                if (!active) return
                sample.missing += dropped
                if (f.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) {
                    first++
                    lastFrame = 0
                    return
                }
                val duration = f.getMetric(FrameMetrics.TOTAL_DURATION)
                val at = f.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
                if (duration <= 0L || at < started) return
                if (dropped == 0 && timeline.duringInteraction(lastFrame, at))
                    sample.gap(at - lastFrame)
                lastFrame = at
                val deadline =
                    if (Build.VERSION.SDK_INT >= 31) f.getMetric(FrameMetrics.DEADLINE) else -1L
                if (
                    sample.add(
                        duration,
                        if (deadline > 0) deadline else (1e9 / hz).roundToLong(),
                        at,
                    )
                ) {
                    frameStages.values.forEachIndexed { i, metric ->
                        sample.stages[i] =
                            if (metric == FrameMetrics.GPU_DURATION && Build.VERSION.SDK_INT < 31)
                                -1
                            else f.getMetric(metric)
                    }
                }
            }
        }

        fun attach(target: Window) {
            if (binding != null) return
            val viewDisplay = target.decorView.display ?: return
            val b = Binding(target, viewDisplay.displayId)
            binding = b
            worker.post {
                b.updateRate()
                worker.postDelayed(tick, 1000)
            }
            displays?.registerDisplayListener(b, worker)
            target.addOnFrameMetricsAvailableListener(b, worker)
            event("首页窗口进入前台")
        }

        fun detach() {
            val b = binding ?: return
            b.active = false
            b.target.removeOnFrameMetricsAvailableListener(b)
            displays?.unregisterDisplayListener(b)
            binding = null
            worker.post {
                worker.removeCallbacks(tick)
                flush()
            }
            event("结束本段前台采集")
        }

        fun close() {
            worker.post {
                worker.removeCallbacks(tick)
                try {
                    files.close()
                } catch (e: IOException) {
                    main.post { status = "采集文件写入失败：" + e.message.orEmpty() }
                }
                main.post { finishing = false }
                thread.quitSafely()
            }
        }

        private fun flush() {
            val s = sample
            val now = System.nanoTime()
            val overlap = if (s.count > 0) timeline.overlap(s.at, s.at + s.worst) else ""
            val stage =
                s.stages.indices
                    .filter { s.stages[it] >= 0 }
                    .maxByOrNull { s.stages[it] }
                    ?.let { frameStages.keys.elementAt(it) }
                    .orEmpty()
            val runtime = Runtime.getRuntime()
            val values =
                mutableMapOf<String, Any?>(
                    "类型" to "采样",
                    "距开始ms" to elapsed(now),
                    "刷新率Hz" to hz,
                    "绘制帧" to s.count,
                    "超预算帧" to s.slow,
                    "交互帧间隔数" to s.interactionPairs,
                    "交互绘制FPS" to
                        if (s.interactionPairs > 0)
                            java.lang.String.format(
                                java.util.Locale.ROOT,
                                "%.1f",
                                s.interactionPairs * 1e9 / s.interactionTime,
                            )
                        else null,
                    "交互最长间隔ms" to if (s.interactionPairs > 0) ms(s.maxGap) else null,
                    "回调漏报" to s.missing,
                    "首帧" to first,
                    "Java堆MiB" to (runtime.totalMemory() - runtime.freeMemory()) / 1048576,
                    "原生堆MiB" to Debug.getNativeHeapAllocatedSize() / 1048576,
                    "累计GC" to Debug.getRuntimeStat("art.gc.gc-count"),
                    "温控级别" to if (Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus else null,
                )
            if (s.count > 0) {
                values.putAll(
                    mapOf(
                        "P95耗时ms" to if (s.percentile95() == 1000) "1000+" else s.percentile95(),
                        "最慢帧开始ms" to elapsed(s.at),
                        "最慢帧ms" to ms(s.worst),
                        "该帧预算ms" to ms(s.budget),
                        "重叠操作" to overlap,
                        "耗时最长阶段" to stage,
                    )
                )
                frameStages.keys.forEachIndexed { i, key -> values["${key}ms"] = ms(s.stages[i]) }
            }
            write { files.row(values) }
            total += s.count
            slow += s.slow
            if (s.worst > longest) {
                longest = s.worst
                worstDescription =
                    "最慢帧在第 ${elapsed(s.at)/1000} 秒，${ms(s.worst)} ms（预算 ${ms(s.budget)} ms）。" +
                        (if (stage.isEmpty()) "" else "最长阶段为$stage。") +
                        if (overlap.isEmpty()) "" else "同期操作：$overlap。"
            }
            val message = "累计 $total 帧，$slow 帧超预算。$worstDescription"
            main.post { if (session === this || finishing) summary = message }
            sample = FrameSample()
            first = 0
        }
    }
}
