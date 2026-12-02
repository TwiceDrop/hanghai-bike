package cn.hanghai.bike

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.StateFlow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SourcesSheet(
    catalog: Catalog,
    version: Long,
    checks: StateFlow<StationCheckStatus>,
    checkNow: () -> Unit,
    openDrafts: () -> Unit,
    performance: () -> Unit,
    close: () -> Unit,
) {
    val status by checks.collectAsState()
    ModalBottomSheet(onDismissRequest = close, shape = RoundedCornerShape(29.dp, 29.dp)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            Text(
                "离线数据",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            OutlinedButton(onClick = performance) { Text("首页性能调试") }
            Text("站点数据版本 v$version")
            val last = if (status.lastSuccess == 0L) "尚无记录"
                else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(status.lastSuccess))
            Text("上次成功检查：$last", style = MaterialTheme.typography.bodySmall)
            if (status.checking) Text("正在检查站点更新…")
            else status.result?.let { Text(it.label) }
            OutlinedButton(
                onClick = checkNow,
                enabled = !status.checking,
            ) { Text("立即检查更新") }
            OutlinedButton(onClick = openDrafts) { Text("站点上报草稿") }
            Text("本机缓存 ${catalog.stations.size} 个有效坐标点。杭州来自 2026 年 11 月公开底表，海宁来自 2023 年 7 月快照。")
            Text("部分站点已经叮达样本核对。站点坐标按跨城样本估算对齐，临近道路的接入段和停车区域需以现场为准。")
            Text(
                "离线地图与地名覆盖杭州市及海宁市行政边界，来源为 2026-11-01 的 OpenStreetMap 数据。步行距离含选点和站点接入道路的估算。跨城换借使用南大街南。"
            )
            Text(
                "轨道票价取自 2026-11-06 站间表快照（OpenMetro、杭州地铁查询、杭州日报转载的杭海城际票价图）。在临平南高铁站分段计价。线路来自 OpenStreetMap，时间为静态估算。"
            )
            Text(
                "骑行道路和地图 © OpenStreetMap contributors · ODbL 1.0\nopenstreetmap.org/copyright",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
