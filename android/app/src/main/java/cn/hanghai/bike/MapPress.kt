package cn.hanghai.bike

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.isOutOfBounds

/** Leave a moved, consumed or multi-finger sequence to the transform/scroll detectors until all fingers lift. */
private suspend fun AwaitPointerEventScope.singleRelease(down: PointerInputChange): Offset? {
    while (true) {
        val change = awaitPointerEvent().changes.singleOrNull() ?: return null
        if (change.id != down.id || change.isConsumed || change.isOutOfBounds(size, extendedTouchPadding) ||
            (change.position - down.position).getDistance() > viewConfiguration.touchSlop
        ) return null
        if (!change.pressed) {
            change.consume()
            return change.position
        }
        if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) return null
    }
}

internal suspend fun PointerInputScope.detectMapPresses(onTap: (Offset) -> Unit, onHold: (Offset) -> Unit) {
    awaitEachGesture { handleMapPress(onTap, onHold) }
}

internal suspend fun AwaitPointerEventScope.handleMapPress(onTap: (Offset) -> Unit, onHold: (Offset) -> Unit) {
    val down = awaitFirstDown()
    if (currentEvent.changes.size != 1) return
    down.consume()
    // A null release is a cancelled press; only expiry of the system timeout fires the hold.
    val finished = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
        singleRelease(down)?.let(onTap)
        true
    }
    if (finished == null) {
        onHold(down.position)
        do {
            val event = awaitPointerEvent()
            event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    }
}
