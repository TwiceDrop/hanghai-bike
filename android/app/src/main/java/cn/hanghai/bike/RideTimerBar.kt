package cn.hanghai.bike

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    val colors = MaterialTheme.colorScheme
    val remaining = timer.remainingLimitMs(now)
    val due = timer.reminderDue(now)
    val accent = if (due) colors.error else colors.primary
    val container =
        if (due) colors.errorContainer.copy(alpha = 0.6f)
        else colors.surface
    Surface(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        shape = RoundedCornerShape(14.dp),
        color = container,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
    ) {
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Box(modifier = Modifier.width(4.dp).fillMaxHeight().background(accent))
            Column(
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    StationBadge(
                        text =
                            when {
                                remaining < 0 -> "免费时长已超"
                                due -> "请准备还车"
                                else -> "免费还车计时"
                            },
                        accent = accent,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    Text(
                        text = formatTimerDuration(remaining),
                        style =
                            tabularStyle(
                                MaterialTheme.typography.titleLarge.copy(
                                    fontSize = 21.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            ),
                        color = accent,
                    )
                }
                timer.targetStation?.let { target ->
                    Text(
                        text = "目标还车点 · $target",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurface,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (!notificationsEnabled) {
                    Text(
                        text = "未授权通知，仅在应用内显示计时",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    OutlinedButton(
                        onClick = onReset,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("还车再借(重置)", style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(
                        onClick = onStop,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("停止", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}
