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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private fun Context.permitted(permission: String) =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

private fun Location.ageNs(nowNs: Long = SystemClock.elapsedRealtimeNanos()): Long =
    (nowNs - elapsedRealtimeNanos).let { if (it < 0L) Long.MAX_VALUE else it }

private fun Location.recent() = ageNs() in 0L..120_000_000_000L

private fun Location.usableForDisplay() = ageNs() in 0L..300_000_000_000L

private val Location.errorMetres: Float
    get() =
        accuracy.takeIf { hasAccuracy() && it.isFinite() && it >= 0f } ?: Float.POSITIVE_INFINITY

internal fun preciseLocation(errorMetres: Float) = errorMetres in 0f..80f

// Publish the first usable fix, then only a substantial improvement or a precise fix.
internal fun improvesLocation(previous: Float?, candidate: Float) =
    previous == null ||
        (candidate < previous && (preciseLocation(candidate) || candidate <= previous * 0.8f))

internal fun shouldPollLocation(
    lastPollElapsedNs: Long?,
    nowElapsedNs: Long,
    fixAgeNs: Long?,
    errorMetres: Float?,
    cooldownNs: Long = 45_000_000_000L,
): Boolean {
    if (fixAgeNs == null || errorMetres == null || fixAgeNs !in 0L..120_000_000_000L) return true
    if (preciseLocation(errorMetres)) return false
    if (
        lastPollElapsedNs != null &&
            (nowElapsedNs - lastPollElapsedNs) in 0L until cooldownNs &&
            errorMetres <= 150f
    ) {
        return false
    }
    return true
}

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
    var fineAllowed by remember { mutableStateOf(ctx.permitted(ACCESS_FINE_LOCATION)) }
    var fix by remember { mutableStateOf<Location?>(null) }
    var lastPollElapsedNs by remember { mutableStateOf<Long?>(null) }
    fun locationEnabled() = manager != null && LocationManagerCompat.isLocationEnabled(manager)
    var enabled by remember { mutableStateOf(locationEnabled()) }
    fun refresh() {
        val wasEnabled = enabled
        enabled = locationEnabled()
        val fine = ctx.permitted(ACCESS_FINE_LOCATION)
        if ((fineAllowed && !fine) || !enabled) fix = null
        if ((!fineAllowed && fine) || (!wasEnabled && enabled)) lastPollElapsedNs = null
        fineAllowed = fine
        allowed = fine || ctx.permitted(ACCESS_COARSE_LOCATION)
        if (!allowed || !enabled || fix?.usableForDisplay() != true) fix = null
    }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refresh()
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
    LaunchedEffect(resumed, enabled, allowed, fineAllowed, manager) {
        if (!resumed || !enabled || !allowed || manager == null) return@LaunchedEffect
        fun accept(loc: Location) {
            if (
                loc.recent() &&
                    improvesLocation(fix?.takeIf { it.recent() }?.errorMetres, loc.errorMetres)
            )
                fix = loc
        }
        fun preciseFix() = fix?.let { it.recent() && preciseLocation(it.errorMetres) } == true
        val nowNs = SystemClock.elapsedRealtimeNanos()
        if (
            !shouldPollLocation(
                lastPollElapsedNs = lastPollElapsedNs,
                nowElapsedNs = nowNs,
                fixAgeNs = fix?.ageNs(nowNs),
                errorMetres = fix?.errorMetres,
            )
        )
            return@LaunchedEffect
        var listening = false
        val listener =
            object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (listening) accept(location)
                }

                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

                override fun onProviderEnabled(provider: String) {}

                override fun onProviderDisabled(provider: String) {}
            }
        try {
            val providers =
                listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter {
                    (it != LocationManager.GPS_PROVIDER || fineAllowed) &&
                        manager.isProviderEnabled(it)
                }
            providers
                .mapNotNull(manager::getLastKnownLocation)
                .filter { it.recent() }
                .minWithOrNull(
                    compareBy<Location> { it.errorMetres }
                        .thenByDescending { it.elapsedRealtimeNanos }
                )
                ?.let(::accept)
            if (preciseFix() || providers.isEmpty()) return@LaunchedEffect
            lastPollElapsedNs = SystemClock.elapsedRealtimeNanos()
            listening = true
            for (provider in providers) manager.requestLocationUpdates(
                provider,
                1000L,
                0f,
                listener,
                Looper.getMainLooper(),
            )
            withTimeoutOrNull(10_000L) { snapshotFlow { preciseFix() }.first { it } }
        } catch (_: SecurityException) {
            refresh()
        } finally {
            if (listening) {
                listening = false
                try {
                    manager.removeUpdates(listener)
                } catch (_: SecurityException) {}
            }
        }
    }
    return fix?.takeIf { allowed && enabled }?.let { GeoPoint(it.longitude, it.latitude) }
}
