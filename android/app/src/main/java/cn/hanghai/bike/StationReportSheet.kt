package cn.hanghai.bike

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.util.Locale

/** The saved activity state contains only the editor location. Draft contents live in private preferences. */
internal class StationReportEditor(
    val drafts: StationReportDrafts,
    initial: StationReport? = null,
    picking: Boolean = false,
    listing: Boolean = false,
) {
    var report by mutableStateOf(initial)
        private set
    var pickingPoint by mutableStateOf(picking && initial != null)
        private set
    var listingDrafts by mutableStateOf(listing)
        private set

    fun edit(value: StationReport) {
        drafts.save(value)
        report = value
        listingDrafts = false
    }

    fun pickPoint() { pickingPoint = true }
    fun finishPicking(point: ReportPoint? = null) {
        if (point != null) report?.let { edit(it.copy(proposed = it.proposed.copy(point = point))) }
        pickingPoint = false
    }

    fun close() {
        report = null
        pickingPoint = false
        listingDrafts = false
    }

    fun list() {
        close()
        listingDrafts = true
    }
}

@Composable
internal fun rememberStationReportEditor(): StationReportEditor {
    val context = LocalContext.current.applicationContext
    val drafts = remember(context) { StationReportDrafts(context) }
    return rememberSaveable(saver = listSaver(
        save = { listOf(it.report?.reportId.orEmpty(), it.pickingPoint, it.listingDrafts) },
        restore = { StationReportEditor(drafts, drafts.get(it[0] as String), it[1] as Boolean, it[2] as Boolean) },
    )) { StationReportEditor(drafts) }
}

private fun ReportPoint.label() = String.format(Locale.ROOT, "%.7f, %.7f", lonE7 / 1e7, latE7 / 1e7)

private fun copyBody(context: Context, report: StationReport): Boolean {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
    return try {
        clipboard.setPrimaryClip(ClipData.newPlainText("站点上报内容", report.issueBody()))
        true
    } catch (_: SecurityException) {
        false
    }
}

private fun online(context: Context): Boolean {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
    return manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StationReportSheet(editor: StationReportEditor) {
    val context = LocalContext.current
    if (editor.listingDrafts) {
        var entries by remember { mutableStateOf(editor.drafts.all()) }
        var deleting by remember { mutableStateOf<StationReport?>(null) }
        AlertDialog(
            onDismissRequest = editor::close, title = { Text("站点上报草稿") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (entries.isEmpty()) Text("暂无草稿，可在地图上长按上报杭州站点。")
                    for (entry in entries) Row {
                        TextButton(onClick = { editor.edit(entry) }, modifier = Modifier.weight(1f)) {
                            Text("${entry.type.label} · ${entry.proposed.name.ifBlank { entry.proposed.point.label() }}")
                        }
                        TextButton(onClick = { deleting = entry }) { Text("删除") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = editor::close) { Text("关闭") } },
        )
        deleting?.let { entry -> AlertDialog(
            onDismissRequest = { deleting = null }, text = { Text("删除这份本地上报草稿？") },
            confirmButton = { TextButton(onClick = {
                editor.drafts.remove(entry.reportId)
                entries = editor.drafts.all()
                deleting = null
            }) { Text("删除草稿") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        ) }
        return
    }
    val report = editor.report ?: return
    if (editor.pickingPoint) return
    val issueError = report.validationMessage()
    val prefill = remember(report) { if (issueError == null) report.prefillUrl() else null }
    var message by remember(report) { mutableStateOf<String?>(null) }
    ModalBottomSheet(
        onDismissRequest = editor::close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (report.original == null) "上报未收录站点" else "纠错 / 搬迁 / 撤销", style = MaterialTheme.typography.titleLarge)
            if (report.original == null) Text("仅收集杭州公共自行车站点。")
            report.original?.let { original ->
                Text("原站：${original.name} · ${report.stationId}\n原坐标：${original.point.label()}（WGS84）")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (type in listOf(StationReportType.Correct, StationReportType.Move, StationReportType.Retire)) {
                        FilterChip(selected = report.type == type, onClick = { editor.edit(report.changeType(type)) },
                            label = { Text(type.label) })
                    }
                }
            }
            if (report.type == StationReportType.Add || report.type == StationReportType.Move) {
                Text("建议位置：${report.proposed.point.label()}（WGS84）")
                TextButton(onClick = editor::pickPoint) { Text("在地图上选位置") }
            }
            if (report.type != StationReportType.Retire) {
                val site = report.proposed
                OutlinedTextField(site.name, { editor.edit(report.copy(proposed = site.copy(name = it))) },
                    Modifier.fillMaxWidth(), singleLine = true, label = { Text("杭州站名或附近地标") })
                OutlinedTextField(site.number, { editor.edit(report.copy(proposed = site.copy(number = it))) },
                    Modifier.fillMaxWidth(), singleLine = true, label = { Text("站号（选填）") })
                OutlinedTextField(site.address, { editor.edit(report.copy(proposed = site.copy(address = it))) },
                    Modifier.fillMaxWidth(), singleLine = true, label = { Text("地址（选填）") })
            }
            OutlinedTextField(report.note, { editor.edit(report.copy(note = it)) }, Modifier.fillMaxWidth(),
                label = { Text(if (report.type == StationReportType.Retire) "现场撤销依据" else "现场说明") })
            Text("草稿自动保存在本机。前往 GitHub 后需登录并自行提交，内容会公开。离线时可复制上报内容。", style = MaterialTheme.typography.bodySmall)
            val hint = issueError ?: if (prefill == null) "内容较长，请在空白上报页填写标题，并粘贴复制的完整正文。" else null
            hint?.let { Text(it) }
            message?.let { Text(it) }
            Button(enabled = issueError == null, onClick = {
                val result = openReportPage(prefill, online(context), { copyBody(context, report) }) { uri ->
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
                }
                if (result == ReportHandoff.Opened) {
                    message = null
                    Toast.makeText(context, result.message, Toast.LENGTH_SHORT).show()
                } else message = result.message
            }) { Text(if (issueError == null && prefill == null) "复制并打开空白上报页" else "前往 GitHub 上报") }
            Row {
                TextButton(enabled = issueError == null, onClick = {
                    message = if (copyBody(context, report)) "已复制上报内容" else "暂时无法复制，请稍后重试。"
                }) { Text("复制上报内容") }
                TextButton(onClick = editor::close) { Text("保存并关闭") }
            }
        }
    }
}
