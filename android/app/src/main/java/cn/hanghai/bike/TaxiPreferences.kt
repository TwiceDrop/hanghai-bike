package cn.hanghai.bike

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt

internal data class TaxiPreferences(
    val policy: TaxiPolicy = TaxiPolicy(),
    val order: TaxiOrder = TaxiOrder.Balanced,
    val verifiedOnly: Boolean = false,
    val apiKey: String = "",
)

internal class TaxiSettings(context: Context) {
    private val prefs = context.getSharedPreferences("taxi_preferences", Context.MODE_PRIVATE)

    fun read(): TaxiPreferences {
        val low = prefs.getInt("short", 1000).coerceIn(0, 3000)
        val high = prefs.getInt("long", 5000).coerceIn(maxOf(1000, low + 1), 15000)
        return TaxiPreferences(
            TaxiPolicy(low, high, prefs.getBoolean("less", false)),
            TaxiOrder.entries.find { it.name == prefs.getString("sort", null) }
                ?: TaxiOrder.Balanced,
            prefs.getBoolean("verified", false),
            prefs.getString("web_key", "").orEmpty(),
        )
    }

    fun save(p: TaxiPreferences) {
        prefs
            .edit()
            .putInt("short", p.policy.shortMetres)
            .putInt("long", p.policy.longMetres)
            .putBoolean("less", p.policy.lessCycling)
            .putString("sort", p.order.name)
            .putBoolean("verified", p.verifiedOnly)
            .putString("web_key", p.apiKey)
            .apply()
    }
}

internal fun km(metres: Double) = String.format(Locale.ROOT, "%.1f 公里", metres / 1000)

internal fun yuan(cents: Int) =
    String.format(Locale.ROOT, "%.2f", cents / 100.0).trimEnd('0').trimEnd('.')

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TaxiSettingsDialog(
    settings: TaxiPreferences,
    dismiss: () -> Unit,
    showFareTable: (() -> Unit)? = null,
    save: (TaxiPreferences) -> Unit,
) {
    var low by remember { mutableIntStateOf(settings.policy.shortMetres) }
    var high by remember { mutableIntStateOf(settings.policy.longMetres) }
    var less by remember { mutableStateOf(settings.policy.lessCycling) }
    var verified by remember { mutableStateOf(settings.verifiedOnly) }
    var key by remember { mutableStateOf(settings.apiKey) }
    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("打车规划偏好", style = MaterialTheme.typography.titleLarge)
            Text("优先步骑至 ${km(low.toDouble())}")
            Slider(
                value = low.toFloat(),
                onValueChange = {
                    low = (it / 250).roundToInt() * 250
                    high = maxOf(high, low + 250)
                },
                valueRange = 0f..3000f,
                steps = 11,
            )
            Text("最长愿骑 ${km(high.toDouble())}")
            Slider(
                value = high.toFloat(),
                onValueChange = { high = ((it / 250).roundToInt() * 250).coerceAtLeast(low + 250) },
                valueRange = 1000f..15000f,
                steps = 55,
            )
            androidx.compose.foundation.layout.Row(
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Checkbox(less, { less = it })
                Text("尽量少骑，短途也比较打车")
            }
            androidx.compose.foundation.layout.Row(
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Checkbox(verified, { verified = it })
                Text("仅显示步骑接入可核实的方案")
            }
            OutlinedTextField(
                key,
                { key = it.trim() },
                singleLine = true,
                label = { Text("高德 Web 服务 Key（可选）") },
                modifier = Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation(),
            )
            Text("留空使用杭州本地费率。填写后，对比时会把候选上下车坐标发送给高德查询驾车估价。")
            if (showFareTable != null) {
                TextButton(onClick = showFareTable) { Text("票价明细") }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        save(
                            settings.copy(
                                policy = TaxiPolicy(low, high, less),
                                verifiedOnly = verified,
                                apiKey = key,
                            )
                        )
                    }
                ) {
                    Text("保存")
                }
                TextButton(onClick = dismiss) { Text("取消") }
            }
        }
    }
}
