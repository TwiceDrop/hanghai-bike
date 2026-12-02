package cn.hanghai.bike

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal class RentalSettings(context: Context) {
    private val prefs = context.getSharedPreferences("rental_settings", Context.MODE_PRIVATE)

    fun read(): RentalTiming {
        val pace = prefs.getString("ride_pace", null)
        val style = prefs.getString("ride_style", null)
        return RentalTiming(
            prefs
                .getInt("ride_limit_minutes", RentalTiming.DEFAULT_LIMIT)
                .coerceIn(RentalTiming.limits),
            RidePace.entries.firstOrNull { it.name == pace } ?: RidePace.Standard,
            RideStyle.entries.firstOrNull { it.name == style } ?: RideStyle.Standard,
        )
    }

    fun save(timing: RentalTiming) {
        prefs
            .edit()
            .putInt("ride_limit_minutes", timing.rideLimitMinutes)
            .putString("ride_pace", timing.pace.name)
            .putString("ride_style", timing.style.name)
            .apply()
    }
}

@Composable
internal fun RentalSettingsDialog(
    timing: RentalTiming,
    dismiss: () -> Unit,
    editTaxi: (() -> Unit)? = null,
    save: (RentalTiming) -> Unit,
) {
    var minutes by
        rememberSaveable(timing.rideLimitMinutes) { mutableIntStateOf(timing.rideLimitMinutes) }
    var pace by rememberSaveable(timing.pace) { mutableStateOf(timing.pace) }
    var style by rememberSaveable(timing.style) { mutableStateOf(timing.style) }
    val range = RentalTiming.limits
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("骑行偏好") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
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
                Text("骑行节奏", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (option in RidePace.entries) {
                        FilterChip(pace == option, { pace = option }, { Text(option.label) })
                    }
                }
                Text("骑行路线", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (option in RideStyle.entries) {
                        FilterChip(style == option, { style = option }, { Text(option.label) })
                    }
                }
                if (editTaxi != null) TextButton(onClick = editTaxi) { Text("打车规划偏好") }
            }
        },
        confirmButton = {
            TextButton(onClick = { save(RentalTiming(minutes, pace, style)) }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}
