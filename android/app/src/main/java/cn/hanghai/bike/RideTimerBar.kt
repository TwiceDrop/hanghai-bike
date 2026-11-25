package cn.hanghai.bike

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

@Composable
internal fun RideTimerBar(
    timer: RideTimerSnapshot,
    islandMode: IslandCountdownMode,
    remindersEnabled: Boolean,
    onExactAlarmSettings: (() -> Unit)?,
    onRefresh: () -> Unit,
    onReset: () -> Unit,
    onStop: () -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val refresh by rememberUpdatedState(onRefresh)
    var now by remember(timer) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(timer, lifecycle, remindersEnabled) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var checkedReminder = timer.notified || !remindersEnabled
            var checkedExpiry = timer.remainingLimitMs(SystemClock.elapsedRealtime()) <= 0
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
                if (!checkedExpiry && timer.remainingLimitMs(now) <= 0) {
                    checkedExpiry = true
                    refresh()
                }
                delay(1000L - elapsed % 1000L)
            }
        }
    }
    val remaining = timer.remainingLimitMs(now)
    val due = timer.reminderDue(now)
    val accent = if (due) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f)),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        when {
                            remaining <= 0 -> "免费还车 · 已超时"
                            due -> "请准备还车 · 剩余"
                            else -> "免费还车 · 剩余"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = accent,
                    )
                    Text(
                        formatTimerDuration(remaining).removePrefix("已超时 "),
                        style = tabularStyle(MaterialTheme.typography.headlineMedium),
                        fontWeight = FontWeight.Bold,
                        color = accent,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(
                        onClick = onReset,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                    ) { Text("还车再借(重置)", style = MaterialTheme.typography.labelMedium) }
                    TextButton(onClick = onStop, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("停止") }
                }
            }
            timer.targetStation?.let {
                Text("目标还车点 · $it", style = tabularStyle(MaterialTheme.typography.bodySmall),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(
                islandMode.statusHint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (onExactAlarmSettings != null && !due) {
                TextButton(onClick = onExactAlarmSettings, contentPadding = PaddingValues(0.dp)) {
                    Text("设置精确还车提醒", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
