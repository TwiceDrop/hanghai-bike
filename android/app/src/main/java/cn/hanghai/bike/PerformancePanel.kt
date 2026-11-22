package cn.hanghai.bike

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
internal fun PerformanceControls(open: Boolean, show: (Boolean) -> Unit) {
    val monitor = HomePerformance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val save =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri
            ->
            if (uri != null) scope.launch { monitor.export(context, uri) }
        }
    if (monitor.recording) {
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = MaterialTheme.shapes.medium,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(onClick = { show(true) }) { Text("性能采集中") }
                TextButton(onClick = monitor::mark) {
                    Text(if (monitor.marks == 0) "标记卡顿" else "标记卡顿（${monitor.marks}）")
                }
            }
        }
    }
    if (!open) return
    val hasReport = remember(monitor.recording, monitor.finishing) { monitor.hasReport(context) }
    AlertDialog(
        onDismissRequest = { show(false) },
        title = { Text("首页性能调试") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("开始后照常使用首页，感觉掉帧时点「标记卡顿」。结束后可保存 CSV，按标记时间查看前后的慢帧。")
                if (monitor.summary.isNotEmpty()) Text(monitor.summary)
                if (monitor.status.isNotEmpty()) Text(monitor.status)
                if (monitor.recording) {
                    OutlinedButton(onClick = monitor::stop) { Text("停止采集") }
                } else {
                    if (hasReport) Text("开始新采集会替换上次记录。")
                    OutlinedButton(
                        enabled = !monitor.finishing && !monitor.exporting,
                        onClick = {
                            monitor.start(context)
                            show(false)
                        },
                    ) {
                        Text("开始采集")
                    }
                    if (hasReport)
                        OutlinedButton(
                            enabled = !monitor.finishing && !monitor.exporting,
                            onClick = { save.launch("杭海骑行-首页性能-${System.currentTimeMillis()}.csv") },
                        ) {
                            Text("导出 CSV")
                        }
                }
            }
        },
        confirmButton = { TextButton(onClick = { show(false) }) { Text("回到首页") } },
    )
}
