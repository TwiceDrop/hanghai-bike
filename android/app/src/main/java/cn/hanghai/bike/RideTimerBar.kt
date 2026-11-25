package cn.hanghai.bike

import android.os.SystemClock
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

@Composable
internal fun RideTimerBar(
    timer: RideTimerSnapshot,
    notificationsEnabled: Boolean,
    onRefresh: () -> Unit,
    onReset: () -> Unit,
    onStop: () -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val refresh by rememberUpdatedState(onRefresh)
    var now by remember(timer) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(timer, lifecycle, notificationsEnabled) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var checkedReminder = timer.notified || !notificationsEnabled
            while (true) {
                now = SystemClock.elapsedRealtime()
                if (!timer.isValidForClock(now, System.currentTimeMillis())) {
                    refresh()
                    break
                }
                val elapsed = now - timer.startedElapsedMs
                if (!checkedReminder && timer.reminderDue(now)) {
                    checkedReminder = true
                    refresh()
                }
                delay(1000L - elapsed % 1000L)
            }
        }
    }
    val remaining = timer.remainingLimitMs(now)
    val due = timer.reminderDue(now)
    Surface(
        shape = RoundedCornerShape(16.dp),
        color =
            if (due) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.primaryContainer,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            val duration = formatTimerDuration(remaining)
            Text(
                when {
                    remaining < 0 -> "免费还车 · $duration"
                    due -> "请准备还车 · 剩余 $duration"
                    else -> "免费还车 · 剩余 $duration"
                },
                style = MaterialTheme.typography.titleMedium,
            )
            timer.targetStation?.let { Text("目标还车点 · $it") }
            if (!notificationsEnabled)
                Text("未授权通知，仅在应用内显示计时", style = MaterialTheme.typography.bodySmall)
            FlowRow {
                TextButton(onClick = onReset) { Text("还车再借(重置)") }
                TextButton(onClick = onStop) { Text("停止") }
            }
        }
    }
}
