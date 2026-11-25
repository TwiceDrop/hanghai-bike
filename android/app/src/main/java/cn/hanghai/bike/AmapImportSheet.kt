package cn.hanghai.bike

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

internal data class ShareLookup(val share: AmapShare? = null, val message: String? = null)

internal fun readSharedClipboard(context: Context): String? {
    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    val item = clip.getItemAt(0)
    return (item.text?.toString()?.takeIf { it.isNotBlank() } ?: item.uri?.toString())?.take(5000)
}

@Composable
internal fun lookupAmapShare(query: String, retry: Int = 0): ShareLookup {
    val local = remember(query) { localAmapShare(query) }
    val link = remember(query) { mapShareLink(query) }
    var lookup by
        remember(query, retry) {
            mutableStateOf(
                ShareLookup(local, if (local == null && link != null) "正在读取高德分享…" else null)
            )
        }
    LaunchedEffect(query, retry) {
        if (local == null && link != null) {
            kotlinx.coroutines.delay(240)
            lookup =
                try {
                    val share = runInterruptible(Dispatchers.IO) { resolveAmapShare(query) }
                    ShareLookup(
                        share,
                        if (share == null) "链接中没有可用的杭海位置。可在高德打开具体地点，点「分享 → 复制链接」再粘贴。" else null,
                    )
                } catch (_: IOException) {
                    ShareLookup(message = "暂时无法连接高德，请检查网络后重试。")
                } catch (_: IllegalArgumentException) {
                    ShareLookup(message = "分享格式无法识别，请重新复制高德的地点或路线链接。")
                }
        }
    }
    return lookup
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AmapImportSheet(
    origin: Place?,
    destination: Place?,
    text: String,
    setText: (String) -> Unit,
    dismiss: () -> Unit,
    apply: (Place?, Place?, Boolean) -> Unit,
) {
    val context = LocalContext.current
    var start by rememberSaveable(stateSaver = PlaceSaver) { mutableStateOf<Place?>(null) }
    var end by rememberSaveable(stateSaver = PlaceSaver) { mutableStateOf<Place?>(null) }
    var changed by rememberSaveable { mutableStateOf(false) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val lookup = lookupAmapShare(text, retry)
    val payload = lookup.share
    val route = payload as? AmapShare.Route
    val importedStart = route?.start ?: start
    val importedEnd = route?.end ?: end
    val a = importedStart ?: origin
    val b = importedEnd ?: destination
    val shops = remember(context) { ImportedShops(context) }
    fun updateText(value: String) {
        notice = null
        setText(value.take(5000))
    }
    fun usePoint(place: Place, which: Endpoint) {
        if (which == Endpoint.Origin) start = place else end = place
        changed = true
        updateText("")
    }
    fun confirm(plan: Boolean) {
        importedStart?.let(shops::remember)
        importedEnd?.let(shops::remember)
        apply(importedStart, importedEnd, plan)
    }
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("从高德导入行程", style = MaterialTheme.typography.headlineSmall)
            Text(
                "在高德选好起终点，点「分享 → 复制链接」，再回到这里粘贴。也可以分两次复制地点。",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        notice = if (openAmapPicker(context)) null else "未找到高德地图，可直接粘贴已有的分享链接。"
                    }
                ) {
                    Text("去高德地图")
                }
                FilledTonalButton(
                    onClick = {
                        val value = readSharedClipboard(context)
                        if (value.isNullOrBlank()) notice = "剪贴板没有文字，可在下方长按粘贴。"
                        else {
                            updateText(value)
                            retry++
                        }
                    }
                ) {
                    Text("粘贴剪贴板")
                }
            }
            OutlinedTextField(
                value = text,
                onValueChange = ::updateText,
                modifier = Modifier.fillMaxWidth(),
                maxLines = 3,
                label = { Text("高德路线或地点分享") },
            )
            lookup.message?.let { msg ->
                Text(msg, style = MaterialTheme.typography.bodySmall)
                if (msg != "正在读取高德分享…") TextButton(onClick = { retry++ }) { Text("重新读取") }
            }
            notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (text.isNotBlank() && lookup.message == null && payload == null)
                Text("请粘贴包含高德链接的分享文字。", style = MaterialTheme.typography.bodySmall)
            if (payload is AmapShare.Pin) {
                Text(payload.place.name, style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (which in Endpoint.entries) OutlinedButton(
                        onClick = { usePoint(payload.place, which) }
                    ) {
                        Text("选作${which.label}")
                    }
                }
            }
            if (route != null && (route.start == null || route.end == null)) {
                val missing = if (route.start == null) "起点" else "终点"
                Text("分享中缺少${missing}，请核对下方地点。", style = MaterialTheme.typography.bodySmall)
                TextButton(
                    onClick = {
                        start = route.start ?: start
                        end = route.end ?: end
                        changed = true
                        updateText("")
                        if (!openAmapPicker(context)) notice = "可粘贴另一个地点的分享链接。"
                    }
                ) {
                    Text("去高德补选$missing")
                }
            }
            Text("起点  ${a?.name ?: "未选择"}", style = MaterialTheme.typography.bodyLarge)
            Text("终点  ${b?.name ?: "未选择"}", style = MaterialTheme.typography.bodyLarge)
            val canApply = route != null || (changed && text.isBlank())
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(onClick = { confirm(false) }, enabled = canApply) { Text("只更新地点") }
                Button(
                    onClick = { confirm(true) },
                    enabled = canApply && a != null && b != null,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("确认并规划")
                }
            }
        }
    }
}
