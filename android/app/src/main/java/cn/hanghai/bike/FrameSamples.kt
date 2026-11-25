package cn.hanghai.bike

import android.view.FrameMetrics
import java.util.Locale
import kotlin.math.ceil

internal enum class HomeWork(val label: String) {
    Scroll("首页滚动"),
    Gesture("地图手势"),
    MapDraw("地图绘制"),
    Labels("地名与站点绘制"),
    Streets("街道底图绘制"),
    RouteDraw("行程线绘制"),
    Visible("筛选可见站点"),
    Clusters("后台站点聚合"),
    Layer("后台街道图层"),
    Fares("后台查询票档"),
    Cycling("后台骑行算路"),
    Railway("后台轨道算路"),
    Search("后台地点搜索"),
}

internal fun ms(ns: Long): String =
    if (ns < 0) "" else String.format(Locale.ROOT, "%.2f", ns / 1_000_000.0)

// Only the slowest frame in each sample needs an overlap lookup. The hot path uses fixed arrays.
internal class WorkTimeline {
    private val active = arrayOfNulls<HomeWork>(32)
    private val starts = LongArray(active.size)
    private val done = arrayOfNulls<HomeWork>(2048)
    private val from = LongArray(done.size)
    private val until = LongArray(done.size)
    private var next = 0
    // Worker callbacks can arrive just after the fingers lift. Keep recent interaction spans
    // separately so the per-frame cadence check never has to scan the drawing history.
    private val interactionLock = Any()
    private val activeInteractionStarts = LongArray(active.size) { Long.MAX_VALUE }
    private val interactionStarts = LongArray(16)
    private val interactionEnds = LongArray(16)
    private var recent = 0

    fun duringInteraction(left: Long, right: Long): Boolean {
        if (left <= 0 || right <= left) return false
        synchronized(interactionLock) {
            if (activeInteractionStarts.any { it <= left }) return true
            return interactionStarts.indices.any { i ->
                interactionStarts[i] <= left && interactionEnds[i] >= right
            }
        }
    }

    @Synchronized
    fun begin(work: HomeWork, at: Long = System.nanoTime()): Int {
        val slot = active.indexOf(null)
        if (slot >= 0) {
            active[slot] = work
            starts[slot] = at
            if (work == HomeWork.Scroll || work == HomeWork.Gesture) {
                synchronized(interactionLock) { activeInteractionStarts[slot] = at }
            }
        }
        return slot
    }

    @Synchronized
    fun end(slot: Int, at: Long = System.nanoTime()) {
        if (slot < 0) return
        val work = active[slot] ?: return
        done[next] = work
        from[next] = starts[slot]
        until[next] = at
        next = (next + 1) % done.size
        if (work == HomeWork.Scroll || work == HomeWork.Gesture) {
            synchronized(interactionLock) {
                activeInteractionStarts[slot] = Long.MAX_VALUE
                interactionStarts[recent] = starts[slot]
                interactionEnds[recent] = at
                recent = (recent + 1) % interactionStarts.size
            }
        }
        active[slot] = null
    }

    fun overlap(start: Long, end: Long): String {
        val spent = LongArray(HomeWork.entries.size)
        fun count(work: HomeWork?, left: Long, right: Long) {
            if (work != null && start < right && end > left)
                spent[work.ordinal] += minOf(end, right) - maxOf(start, left)
        }
        // Copy once per reporting interval. UI draw hooks never wait for the history scan.
        val finished: Array<HomeWork?>
        val left: LongArray
        val right: LongArray
        synchronized(this) {
            finished = done.copyOf()
            left = from.copyOf()
            right = until.copyOf()
            for (i in active.indices) count(active[i], starts[i], end)
        }
        for (i in finished.indices) count(finished[i], left[i], right[i])
        return HomeWork.entries
            .filter { spent[it.ordinal] > 0 }
            .joinToString(" | ") { "${it.label} ${ms(spent[it.ordinal])}ms" }
    }
}

internal inline fun <T> measureHome(work: HomeWork, block: () -> T): T {
    val timeline = HomePerformance.timeline ?: return block()
    val slot = timeline.begin(work)
    try {
        return block()
    } finally {
        timeline.end(slot)
    }
}

internal val frameStages =
    linkedMapOf(
        "等待主线程" to FrameMetrics.UNKNOWN_DELAY_DURATION,
        "输入" to FrameMetrics.INPUT_HANDLING_DURATION,
        "动画" to FrameMetrics.ANIMATION_DURATION,
        "布局测量" to FrameMetrics.LAYOUT_MEASURE_DURATION,
        "绘制" to FrameMetrics.DRAW_DURATION,
        "同步" to FrameMetrics.SYNC_DURATION,
        "提交绘制命令" to FrameMetrics.COMMAND_ISSUE_DURATION,
        "交换缓冲" to FrameMetrics.SWAP_BUFFERS_DURATION,
        "GPU" to FrameMetrics.GPU_DURATION,
    )

// Rounded-up millisecond histogram; the final bucket contains all frames >= 1000 ms.
internal class FrameSample {
    var count = 0
    var slow = 0
    var missing = 0
    var worst = 0L
    var budget = 0L
    var at = 0L
    val stages = LongArray(frameStages.size) { -1 }
    private val bins = IntArray(1001)
    var interactionPairs = 0
    var interactionTime = 0L
    var maxGap = 0L

    fun gap(nanos: Long) {
        interactionPairs++
        interactionTime += nanos
        maxGap = maxOf(maxGap, nanos)
    }

    fun add(duration: Long, deadline: Long, start: Long): Boolean {
        count++
        if (duration > deadline) slow++
        bins[((duration + 999_999) / 1_000_000).coerceIn(0, 1000).toInt()]++
        if (duration <= worst) return false
        worst = duration
        budget = deadline
        at = start
        return true
    }

    fun percentile95(): Int {
        var remaining = ceil(count * .95).toInt()
        for (i in bins.indices) {
            remaining -= bins[i]
            if (remaining <= 0) return i
        }
        return 0
    }
}
