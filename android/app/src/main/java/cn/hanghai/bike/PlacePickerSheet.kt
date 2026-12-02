package cn.hanghai.bike

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlacePicker(
    store: CityMap?,
    initialText: String,
    endpoint: Endpoint,
    around: GeoPoint?,
    dismiss: () -> Unit,
    onMap: () -> Unit,
    select: (Place) -> Unit,
    retryMap: (() -> Unit)? = null,
    stations: StationSnapshot,
) {
    var query by rememberSaveable(endpoint, initialText) { mutableStateOf(initialText) }
    var rawGcj by rememberSaveable { mutableStateOf(true) }
    var retryImport by remember { mutableIntStateOf(0) }
    var importMessage by remember { mutableStateOf<String?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var tab by rememberSaveable(endpoint, initialText) { mutableStateOf("全部") }
    val showSaved = tab == "已导入"
    val shops = remember(context) { ImportedShops(context) }
    val input = if (showSaved) "" else query
    val link = remember(input) { mapShareLink(input) }
    val direct = remember(input, rawGcj) { parseMapPlace(input, rawGcj) }
    val lookup = lookupAmapShare(input, retryImport)
    val parsed =
        when (val result = lookup.share) {
            is AmapShare.Pin -> result.place
            is AmapShare.Route -> if (endpoint == Endpoint.Origin) result.start else result.end
            null -> null
        }
    var pasteAsDestination by
        rememberSaveable(endpoint, initialText) { mutableStateOf<String?>(null) }
    val imported = if (link == null) direct else parsed
    LaunchedEffect(pasteAsDestination, imported) {
        if (endpoint == Endpoint.Destination && pasteAsDestination == query && imported != null) {
            pasteAsDestination = null
            shops.remember(imported)
            select(imported)
        }
    }
    var results by remember(store) { mutableStateOf(emptyList<MapPlace>()) }
    var busy by remember(store) { mutableStateOf(true) }
    LaunchedEffect(store, query, tab, around) {
        if (showSaved) return@LaunchedEffect
        if (store == null) {
            busy = true
            return@LaunchedEffect
        }
        busy = true
        kotlinx.coroutines.delay(140)
        results =
            if (link != null || direct != null) emptyList()
            else
                withContext(Dispatchers.IO) {
                    measureHome(HomeWork.Search) { store.search(query, around, tab) }
                }
        busy = false
    }
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().imePadding().padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("选择${endpoint.label}", style = MaterialTheme.typography.headlineSmall)
                TextButton(onClick = onMap) { Text("地图选点") }
            }
            if (!showSaved && endpoint == Endpoint.Destination) {
                Text("在高德的地点详情点「分享 → 复制链接」，回来后粘贴为终点。", style = MaterialTheme.typography.bodySmall)
                Button(
                    onClick = {
                        val clipboard = readSharedClipboard(context)
                        if (clipboard.isNullOrBlank()) importMessage = "剪贴板没有分享链接，可在下方长按粘贴。"
                        else {
                            query = clipboard
                            pasteAsDestination = clipboard
                            importMessage =
                                if (
                                    mapShareLink(clipboard) == null &&
                                        parseMapPlace(clipboard) == null
                                )
                                    "请复制高德地点的分享链接。"
                                else null
                            retryImport++
                        }
                    }
                ) {
                    Text("粘贴为终点")
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = {
                    pasteAsDestination = null
                    importMessage = null
                    query = it.take(5000)
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(if (showSaved) "搜索已导入的地址" else "搜店名、地址，或粘贴高德分享、经纬度") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (item in listOf("全部", "杭州", "海宁", "已导入")) FilterChip(
                    tab == item,
                    {
                        pasteAsDestination = null
                        tab = item
                    },
                    { Text(item) },
                )
            }
            if (showSaved) {
                ImportedPlaceList(shops, stations, query, select)
                Spacer(Modifier.height(10.dp))
                return@Column
            }
            if (direct != null && link == null)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(rawGcj, { rawGcj = true }, { Text("高德坐标") })
                    FilterChip(!rawGcj, { rawGcj = false }, { Text("GPS 坐标") })
                }
            if (imported != null)
                Button(
                    onClick = {
                        shops.remember(imported)
                        select(imported)
                    }
                ) {
                    Text("使用" + imported.name)
                }
            (if (link != null) lookup.message else importMessage)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
                if (link != null && it != "正在读取高德分享…")
                    TextButton(onClick = { retryImport++ }) { Text("重新读取") }
            }
            if (lookup.share is AmapShare.Route && parsed == null)
                Text("分享中没有可定位的${endpoint.label}，请单独复制这个地点。")
            if (query.isNotBlank() && link == null && direct == null)
                TextButton(
                    onClick = {
                        if (!searchAmap(context, query, around))
                            importMessage = "请安装高德地图，或使用下方离线结果。"
                    }
                ) {
                    Text("去高德搜「${query.take(18)}」")
                }
            if (link != null || imported != null) Spacer(Modifier.height(2.dp))
            else if (retryMap != null) MapLoadRetry(retryMap)
            else if (busy)
                Text(if (store == null) "正在准备离线地名库…" else "正在查找…", Modifier.padding(10.dp))
            else if (query.isBlank() && results.isEmpty()) Spacer(Modifier.height(2.dp))
            else if (results.isEmpty()) Text("本地未收录，可去高德搜店名，再分享给杭海骑行。", Modifier.padding(10.dp))
            else
                LazyColumn(Modifier.heightIn(max = 430.dp)) {
                    items(results) { hit ->
                        Surface(
                            onClick = { select(hit.place) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(vertical = 9.dp, horizontal = 6.dp)) {
                                Text(hit.place.name, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    listOf(hit.city, hit.category, hit.address)
                                        .filter(String::isNotBlank)
                                        .joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
internal fun MapLoadRetry(onRetry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("离线地图读取失败", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onRetry) { Text("重新加载") }
    }
}

@Composable
private fun ImportedPlaceList(shops: ImportedShops, stations: StationSnapshot, query: String, select: (Place) -> Unit) {
    var saved by remember(shops, stations.revision) { mutableStateOf(shops.rebind(stations)) }
    val matches =
        remember(saved, query) {
            val key = searchKey(query)
            saved.filter { searchKey(it.name).contains(key) }
        }
    if (matches.isEmpty()) {
        Text(if (saved.isEmpty()) "还没有导入的地址" else "没有找到匹配的已导入地址", Modifier.padding(10.dp))
        return
    }
    LazyColumn(Modifier.heightIn(max = 430.dp)) {
        items(matches) { place ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Surface(onClick = { select(place) }, modifier = Modifier.weight(1f)) {
                    Column(Modifier.padding(vertical = 9.dp, horizontal = 6.dp)) {
                        Text(place.name, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            String.format(
                                Locale.ROOT,
                                "GPS %.5f, %.5f",
                                place.point.lon,
                                place.point.lat,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                TextButton(
                    onClick = { saved = shops.remove(place) },
                    modifier = Modifier.semantics { contentDescription = "删除${place.name}" },
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
