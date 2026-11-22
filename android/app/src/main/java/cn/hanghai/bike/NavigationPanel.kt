package cn.hanghai.bike

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay

@SuppressLint("MissingPermission")
@Composable
fun NavigationPanel(route: Journey, onPosition: (GeoPoint?) -> Unit, stop: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val manager =
        remember(context) { context.getSystemService(Context.LOCATION_SERVICE) as LocationManager }
    fun permitted() =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    var permission by remember { mutableStateOf(permitted()) }
    var foreground by remember { mutableStateOf(false) }
    var fix by remember { mutableStateOf<Location?>(null) }
    var gpsMessage by remember { mutableStateOf("等待 GPS 定位") }
    val permissions =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            permission = permitted()
        }
    fun requestGps() =
        permissions.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            )
        )
    LaunchedEffect(Unit) { if (!permission) requestGps() }
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view, foreground) {
        val previous = view.keepScreenOn
        if (foreground) view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, _ ->
            foreground = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            permission = permitted()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    var stage by
        rememberSaveable(route.origin.point.lon, route.destination.point.lon) {
            mutableIntStateOf(0)
        }
    val leg = route.legs.getOrNull(stage)
    val line = remember(leg) { leg?.let { Guidance(it.path.points) } }
    var progress by remember(leg) { mutableStateOf<Progress?>(null) }
    val positionCallback by rememberUpdatedState(onPosition)
    DisposableEffect(manager, permission, foreground, leg == null) {
        val listener =
            object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    val age = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
                    if (age in 0..20_000_000_000L) fix = location
                }

                override fun onProviderDisabled(provider: String) {
                    fix = null
                    gpsMessage = "请开启系统定位"
                }

                override fun onProviderEnabled(provider: String) {
                    gpsMessage = "等待 GPS 定位"
                }

                @Deprecated("Deprecated in Android")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            }
        if (permission && foreground && leg != null) {
            try {
                if (manager.getProvider(LocationManager.GPS_PROVIDER) != null) {
                    gpsMessage =
                        if (manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) "等待 GPS 定位"
                        else "请开启系统定位"
                    manager.requestLocationUpdates(
                        LocationManager.GPS_PROVIDER,
                        1000L,
                        1f,
                        listener,
                        Looper.getMainLooper(),
                    )
                } else gpsMessage = "设备没有可用的 GPS"
            } catch (_: SecurityException) {
                permission = false
            }
        }
        onDispose {
            try {
                manager.removeUpdates(listener)
            } catch (_: SecurityException) {
                /* Permission revoked. */
            }
            fix = null
            positionCallback(null)
        }
    }
    LaunchedEffect(fix, stage) {
        val sample = fix
        if (sample == null) {
            progress = null
            positionCallback(null)
            return@LaunchedEffect
        }
        if (leg == null || line == null) return@LaunchedEffect
        val point = GeoPoint(sample.longitude, sample.latitude)
        positionCallback(point)
        if (sample.hasAccuracy() && sample.accuracy <= 50) {
            val match = line.locate(point, progress?.along)
            progress = match
            if (
                match.remaining <= 18 &&
                    point.distanceTo(leg.to.point) <= 18 &&
                    (leg.mode == TravelMode.Ride ||
                        stage == route.legs.lastIndex ||
                        leg.path.metres > 35)
            ) {
                stage++
            }
        } else progress = null
        delay(
            ((sample.elapsedRealtimeNanos - SystemClock.elapsedRealtimeNanos()) / 1_000_000 +
                    20_000)
                .coerceAtLeast(1)
        )
        gpsMessage = "GPS 信号中断，等待新位置"
        fix = null
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(leg?.title() ?: "已到达终点", style = MaterialTheme.typography.titleMedium)
            if (leg != null) {
                val match = progress
                val guidance =
                    when {
                        !permission -> "骑行导航需要精确位置权限"
                        fix == null -> gpsMessage
                        match == null -> "定位精度不足，等待更准确的位置"
                        match.gap > 50 -> "已偏离路线约 ${formatDistance(match.gap)}，请返回路线"
                        else -> {
                            val next = line?.turns?.firstOrNull { it.along > match.along + 4 }
                            if (next != null && next.along - match.along <= 200)
                                "前方 ${formatDistance(next.along - match.along)}${next.direction}"
                            else "沿路线前行，本段剩余 ${formatDistance(match.remaining)}"
                        }
                    }
                Text(guidance)
                if (match != null && match.gap <= 50) {
                    val remaining =
                        match.remaining + route.legs.drop(stage + 1).sumOf { it.path.metres }
                    Text("第 ${stage + 1}/${route.legs.size} 段 · 全程剩余 ${formatDistance(remaining)}")
                }
            }
            Row {
                if (!permission && leg != null)
                    TextButton(
                        onClick = {
                            val uri =
                                android.net.Uri.fromParts("package", context.packageName, null)
                            context.startActivity(
                                android.content.Intent(
                                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    uri,
                                )
                            )
                        }
                    ) {
                        Text("定位权限设置")
                    }
                if (permission && gpsMessage == "请开启系统定位" && fix == null)
                    TextButton(
                        onClick = {
                            context.startActivity(
                                android.content.Intent(
                                    android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS
                                )
                            )
                        }
                    ) {
                        Text("开启定位")
                    }
                if (leg != null && stage < route.legs.lastIndex)
                    TextButton(onClick = { stage++ }) { Text("已完成本段") }
                TextButton(onClick = stop) { Text("结束导航") }
            }
        }
    }
}
