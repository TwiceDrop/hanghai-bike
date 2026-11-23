package cn.hanghai.bike

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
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
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay

private fun Context.permitted(permission: String) =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

private fun Location.recent() =
    (SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos) in 0L..120_000_000_000L

@SuppressLint("MissingPermission")
@Composable
internal fun rememberHomeLocation(active: Boolean): GeoPoint? {
    val ctx = LocalContext.current
    val manager = remember(ctx) { ctx.getSystemService(LocationManager::class.java) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumed by remember {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var asked by rememberSaveable { mutableStateOf(false) }
    var allowed by remember {
        mutableStateOf(ctx.permitted(ACCESS_COARSE_LOCATION) || ctx.permitted(ACCESS_FINE_LOCATION))
    }
    var point by remember { mutableStateOf<GeoPoint?>(null) }
    var timedOut by remember { mutableStateOf(false) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            allowed = ctx.permitted(ACCESS_COARSE_LOCATION) || ctx.permitted(ACCESS_FINE_LOCATION)
        }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumed = true
                allowed =
                    ctx.permitted(ACCESS_COARSE_LOCATION) || ctx.permitted(ACCESS_FINE_LOCATION)
            }
            if (event == Lifecycle.Event.ON_PAUSE) resumed = false
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val enabled =
        remember(active, resumed, manager) {
            active && resumed && manager != null && LocationManagerCompat.isLocationEnabled(manager)
        }
    LaunchedEffect(enabled, allowed) {
        if (enabled && !allowed && !asked) {
            asked = true
            launcher.launch(arrayOf(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION))
        }
    }
    val locating = enabled && allowed && !timedOut && point == null
    LaunchedEffect(locating) {
        if (locating) {
            delay(20_000)
            timedOut = true
        }
    }
    DisposableEffect(locating, manager) {
        if (!locating || manager == null) return@DisposableEffect onDispose {}
        val providers =
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter {
                (it != LocationManager.GPS_PROVIDER || ctx.permitted(ACCESS_FINE_LOCATION)) &&
                    manager.isProviderEnabled(it)
            }
        fun accept(loc: Location) {
            if (loc.recent()) point = GeoPoint(loc.longitude, loc.latitude)
        }
        val listener =
            object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    accept(location)
                }

                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

                override fun onProviderEnabled(provider: String) {}

                override fun onProviderDisabled(provider: String) {}
            }
        try {
            val cached =
                providers
                    .mapNotNull(manager::getLastKnownLocation)
                    .filter { it.recent() }
                    .minByOrNull { it.accuracy }
            if (cached != null) accept(cached)
            else
                for (provider in providers) manager.requestLocationUpdates(
                    provider,
                    0L,
                    0f,
                    listener,
                    Looper.getMainLooper(),
                )
        } catch (_: SecurityException) {
            allowed = false
        }
        onDispose {
            try {
                manager.removeUpdates(listener)
            } catch (_: SecurityException) {}
        }
    }
    return point.takeIf { allowed }
}
