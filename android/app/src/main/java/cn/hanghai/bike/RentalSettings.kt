package cn.hanghai.bike

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.roundToInt

internal class RentalSettings(context: Context) {
    private val prefs = context.getSharedPreferences("rental_settings", Context.MODE_PRIVATE)

    fun read() =
        RentalTiming(
            prefs
                .getInt("ride_limit_minutes", RentalTiming.DEFAULT_LIMIT)
                .coerceIn(RentalTiming.limits)
        )

    fun save(timing: RentalTiming) {
        prefs.edit().putInt("ride_limit_minutes", timing.rideLimitMinutes).apply()
    }
}

@Composable
internal fun RentalSettingsDialog(
    timing: RentalTiming,
    dismiss: () -> Unit,
    save: (RentalTiming) -> Unit,
) {
    var minutes by
        rememberSaveable(timing.rideLimitMinutes) { mutableIntStateOf(timing.rideLimitMinutes) }
    val range = RentalTiming.limits
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("中途换车") },
        text = {
            Column {
                Text("单次骑行上限 $minutes 分钟", style = MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = { minutes-- },
                        enabled = minutes > range.first,
                        modifier = Modifier.semantics { contentDescription = "减少一分钟" },
                    ) {
                        Text("−")
                    }
                    Slider(
                        value = minutes.toFloat(),
                        onValueChange = { minutes = it.roundToInt() },
                        modifier = Modifier.weight(1f).semantics { contentDescription = "单次骑行上限" },
                        valueRange = range.first.toFloat()..range.last.toFloat(),
                        steps = range.last - range.first - 1,
                    )
                    TextButton(
                        onClick = { minutes++ },
                        enabled = minutes < range.last,
                        modifier = Modifier.semantics { contentDescription = "增加一分钟" },
                    ) {
                        Text("+")
                    }
                }
                Text("预计超过这个时长，就会提前找顺路的还车点换借。每次重新借车后重新计时。")
            }
        },
        confirmButton = { TextButton(onClick = { save(RentalTiming(minutes)) }) { Text("保存") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}
