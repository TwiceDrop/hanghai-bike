package cn.hanghai.bike

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

private fun Context.permitted(permission: String) =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

private fun Location.recent() =
    (SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos) in 0L..120_000_000_000L

@SuppressLint("MissingPermission")
@Composable
internal fun rememberHomeLocation(): GeoPoint? {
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
    var fix by remember { mutableStateOf<Location?>(null) }
    fun locationEnabled() = manager != null && LocationManagerCompat.isLocationEnabled(manager)
    var enabled by remember { mutableStateOf(locationEnabled()) }
    fun refresh() {
        enabled = locationEnabled()
        allowed = ctx.permitted(ACCESS_COARSE_LOCATION) || ctx.permitted(ACCESS_FINE_LOCATION)
        if (!allowed || !enabled || fix?.recent() != true) fix = null
    }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            allowed = ctx.permitted(ACCESS_COARSE_LOCATION) || ctx.permitted(ACCESS_FINE_LOCATION)
        }
    DisposableEffect(lifecycle) {
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    refresh()
                }
            }
        ContextCompat.registerReceiver(
            ctx,
            receiver,
            IntentFilter(LocationManager.MODE_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refresh()
                resumed = true
            }
            if (event == Lifecycle.Event.ON_PAUSE) resumed = false
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            ctx.unregisterReceiver(receiver)
        }
    }
    LaunchedEffect(resumed, enabled, allowed) {
        if (resumed && enabled && !allowed && !asked) {
            asked = true
            launcher.launch(arrayOf(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION))
        }
    }
    val locating = resumed && enabled && allowed && fix == null
    DisposableEffect(locating, manager) {
        if (!locating || manager == null) return@DisposableEffect onDispose {}
        val providers =
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter {
                (it != LocationManager.GPS_PROVIDER || ctx.permitted(ACCESS_FINE_LOCATION)) &&
                    manager.isProviderEnabled(it)
            }
        fun accept(loc: Location) {
            if (loc.recent()) fix = loc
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
    return fix?.takeIf { allowed && enabled }?.let { GeoPoint(it.longitude, it.latitude) }
}
