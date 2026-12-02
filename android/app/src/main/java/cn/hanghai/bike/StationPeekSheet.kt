package cn.hanghai.bike

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

internal fun Station.verificationLabel() =
    (if (checked) "叮达样本已核对" else "底表收录（未现场核对）") + (if (date.isBlank()) "" else " · $date")

internal fun RidePath.walkLabel(): String {
    val minutes = ceil(planningMetres() / WALK_METRES_PER_MINUTE).toInt()
    return if (straightLine) "直线 ${formatDistance(metres)} · 步行粗估 $minutes 分钟"
    else "步行 ${formatDistance(metres)} · 约 $minutes 分钟"
}

@Composable
internal fun StationPeekSheet(
    place: Place,
    station: Station?,
    transferIds: Set<String>,
    permanentAvoided: Set<String>,
    avoided: Set<String> = emptySet(),
    hasTrip: Boolean,
    nearby: (Place, Set<String>) -> List<JourneyPlanner.NearbyStation>,
    onInspect: (Place) -> Unit,
    onSelect: (Endpoint, Place) -> Unit,
    onTogglePermanent: (String) -> Unit,
    onAvoid: (String) -> Unit,
    onNavigate: (Place) -> Unit,
    onReport: (Station) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var stations by
        remember(place, avoided) { mutableStateOf<List<JourneyPlanner.NearbyStation>?>(null) }
    var failed by remember(place, avoided) { mutableStateOf(false) }
    LaunchedEffect(place, avoided) {
        try {
            stations = runInterruptible(Dispatchers.Default) { nearby(place, avoided) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("HangHaiBike", "Could not load nearby stations", e)
            failed = true
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(place.name) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (station != null) {
                    Text(station.city)
                    station.number?.takeIf(String::isNotBlank)?.let { number ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("站号 $number", Modifier.weight(1f))
                            TextButton(
                                onClick = {
                                    context.getSystemService(ClipboardManager::class.java)?.let {
                                        clipboard ->
                                        clipboard.setPrimaryClip(
                                            ClipData.newPlainText("站号", number)
                                        )
                                        Toast.makeText(context, "已复制站号", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            ) {
                                Text("复制站号")
                            }
                        }
                    }
                    if (station.address.isNotBlank()) Text(station.address)
                    Text(station.verificationLabel())
                    if (station.acceptsReport()) TextButton(onClick = { onReport(station) }) {
                        Text("纠错 / 搬迁 / 撤销")
                    }
                    if (station.id !in transferIds) {
                        TextButton(onClick = { onTogglePermanent(station.id) }) {
                            Text(if (station.id in permanentAvoided) "取消长期避开" else "长期避开此站（疑似撤点）")
                        }
                        if (hasTrip)
                            TextButton(
                                enabled = station.id !in avoided,
                                onClick = { onAvoid(station.id) },
                            ) {
                                Text(if (station.id in avoided) "当前路线已避开" else "在当前路线避开")
                            }
                    }
                    TextButton(onClick = { onNavigate(station.asPlace()) }) { Text("直接导航过去还车") }
                }
                Text("周边还车点", style = MaterialTheme.typography.titleMedium)
                val results = stations
                when {
                    failed -> Text("周边站点读取失败")
                    results == null -> Text("正在测算步行距离…")
                    results.isEmpty() -> Text("附近没有可用的备选站")
                    else ->
                        for ((option, walk) in results) {
                            TextButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { onInspect(option.asPlace()) },
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(
                                        listOfNotNull(
                                                option.displayName,
                                                option.number?.takeIf(String::isNotBlank)?.let {
                                                    "站号 $it"
                                                },
                                            )
                                            .joinToString(" · ")
                                    )
                                    Text(
                                        walk.walkLabel(),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSelect(Endpoint.Destination, place) }) { Text("设为终点") }
        },
        dismissButton = {
            TextButton(onClick = { onSelect(Endpoint.Origin, place) }) { Text("设为起点") }
        },
    )
}
