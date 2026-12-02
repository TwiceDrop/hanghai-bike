package cn.hanghai.bike

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.IntSize
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import org.junit.Assert.*
import org.junit.Test

class MapPressTest {
    private val origin = Offset(40f, 40f)
    private fun finger(id: Long = 1, at: Offset = origin, down: Boolean = true, before: Boolean = true) =
        PointerInputChange(PointerId(id), 16L, at, down, 0L, origin, before, isInitiallyConsumed = false)

    /** Replay Compose's Main and Final passes. A null input is the platform's long-press timeout. */
    private class Timeout : RuntimeException()
    private class Stream(private val events: Iterator<PointerEvent?>) : AwaitPointerEventScope {
        override val size = IntSize(200, 200)
        override val density = 1f
        override val fontScale = 1f
        override var currentEvent = PointerEvent(emptyList())
        override val viewConfiguration = object : ViewConfiguration {
            override val touchSlop = 8f
            override val longPressTimeoutMillis = 500L
            override val doubleTapMinTimeMillis = 40L
            override val doubleTapTimeoutMillis = 300L
        }

        override suspend fun awaitPointerEvent(pass: PointerEventPass): PointerEvent {
            if (pass != PointerEventPass.Final) currentEvent = events.next() ?: throw Timeout()
            return currentEvent
        }

        override suspend fun <T> withTimeoutOrNull(timeMillis: Long, block: suspend AwaitPointerEventScope.() -> T): T? =
            try { block() } catch (_: Timeout) { null }
    }

    private fun replay(vararg events: PointerEvent?, down: PointerEvent = PointerEvent(listOf(finger(before = false)))): List<String> {
        val stream = Stream((listOf(down) + events).iterator())
        val calls = mutableListOf<String>()
        val gesture: suspend AwaitPointerEventScope.() -> Unit = {
            handleMapPress({ calls.add("tap") }, { calls.add("hold") })
        }
        gesture.startCoroutine(stream, Continuation(EmptyCoroutineContext) { it.getOrThrow() })
        return calls
    }

    @Test fun aShortPressOnlyTapsAndAStationaryHoldOnlyReports() {
        assertEquals(listOf("tap"), replay(PointerEvent(listOf(finger(down = false)))))
        val release = finger(down = false)
        assertEquals(listOf("hold"), replay(PointerEvent(listOf(finger(at = Offset(44f, 40f)))), null, PointerEvent(listOf(release))))
        assertTrue(release.isConsumed)
    }

    @Test fun dragConsumedMovementAndASecondFingerCancelBothCallbacks() {
        val drag = finger(at = Offset(52f, 40f))
        assertTrue(replay(PointerEvent(listOf(drag))).isEmpty())
        assertFalse(drag.isConsumed)
        val second = finger(2, Offset(80f, 40f), before = false)
        assertTrue(replay(PointerEvent(listOf(finger(), second))).isEmpty())
        assertFalse(second.isConsumed)
        val simultaneous = PointerEvent(listOf(finger(before = false), second))
        assertTrue(replay(down = simultaneous).isEmpty())
        assertFalse(simultaneous.changes.any { it.isConsumed })
        assertTrue(replay(PointerEvent(listOf(finger().apply { consume() }))).isEmpty())
    }
}
