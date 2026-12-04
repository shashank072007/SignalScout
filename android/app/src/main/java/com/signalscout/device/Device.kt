package com.signalscout.device

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.net.*
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.telephony.*
import androidx.core.content.ContextCompat
import com.google.android.gms.location.*
import com.google.android.gms.tasks.CancellationTokenSource
import com.signalscout.data.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.coroutines.resume

data class Link(val online: Boolean, val wifi: Boolean, val transport: String,
                val captivePortal: Boolean, val connected: Boolean, val unmetered: Boolean) {
    val internetStatus get() = when {
        online -> "Internet verified by Android"
        captivePortal -> "Wi-Fi sign-in required"
        connected -> "Connected · internet unverified"
        else -> "No active network"
    }
}

fun link(context: Context): Link {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val caps = manager.getNetworkCapabilities(manager.activeNetwork)
    val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    val transport = when {
        caps == null -> "No network"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        wifi -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        else -> "Other network"
    }
    return Link(caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true, wifi,
        transport, caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true,
        caps != null, caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true)
}

fun connections(context: Context) = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    fun update() { trySend(link(context)) }
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = update()
        override fun onLost(network: Network) = update()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = update()
    }
    if (Build.VERSION.SDK_INT >= 24) manager.registerDefaultNetworkCallback(callback)
    else manager.registerNetworkCallback(NetworkRequest.Builder().build(), callback)
    update()
    awaitClose { manager.unregisterNetworkCallback(callback) }
}

fun hasLocation(context: Context) = listOf(Manifest.permission.ACCESS_COARSE_LOCATION,
    Manifest.permission.ACCESS_FINE_LOCATION).any {
    ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
}

fun hasFineLocation(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

fun isAirplaneModeOn(context: Context): Boolean = runCatching {
    android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.AIRPLANE_MODE_ON, 0) != 0
}.getOrDefault(false)

fun Location.point() = Point(latitude, longitude)

fun Location.ageMillis() = (SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos) / 1_000_000

private fun locationPriority(precise: Boolean) =
    if (precise) Priority.PRIORITY_HIGH_ACCURACY else Priority.PRIORITY_BALANCED_POWER_ACCURACY

fun trackingRequest(precise: Boolean) = LocationRequest.Builder(locationPriority(precise),
    if (precise) 3_000 else 12_000)
    .setMinUpdateIntervalMillis(if (precise) 2_000 else 8_000)
    .setMaxUpdateAgeMillis(5_000)
    .setWaitForAccurateLocation(precise)
    .build()

@SuppressLint("MissingPermission")
fun locationUpdates(context: Context, precise: Boolean) = callbackFlow {
    if (!hasLocation(context)) { close(); return@callbackFlow }
    val client = LocationServices.getFusedLocationProviderClient(context)
    val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.takeIf { it.ageMillis() in 0..15_000 }?.let { trySend(it) }
        }
    }
    try {
        client.requestLocationUpdates(trackingRequest(precise), callback, Looper.getMainLooper())
            .addOnFailureListener { close() }
    } catch (_: SecurityException) { close() }
    awaitClose { client.removeLocationUpdates(callback) }
}

@SuppressLint("MissingPermission")
suspend fun currentLocation(context: Context): Location? = withTimeoutOrNull(20_000) {
    if (!hasLocation(context)) return@withTimeoutOrNull null
    suspendCancellableCoroutine { continuation ->
        val token = CancellationTokenSource()
        continuation.invokeOnCancellation { token.cancel() }
        try {
            LocationServices.getFusedLocationProviderClient(context)
                .getCurrentLocation(CurrentLocationRequest.Builder()
                    .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                    .setMaxUpdateAgeMillis(0)
                    .setDurationMillis(18_000)
                    .build(), token.token)
                .addOnCompleteListener { if (continuation.isActive) continuation.resume(it.resultOrNull()) }
        } catch (_: SecurityException) {
            if (continuation.isActive) continuation.resume(null)
        }
    }
}

private fun com.google.android.gms.tasks.Task<Location>.resultOrNull() = if (isSuccessful) result else null

data class Radio(val operator: String?, val technology: String?, val dbm: Int?, val ageSeconds: Long? = null,
                 val rsrp: Int? = null, val rsrq: Int? = null) {
    fun observation(location: Location): Observation? {
        if (operator == null || dbm == null || location.accuracy !in 0.1f..100f ||
            location.ageMillis() !in 0..30_000 || (ageSeconds ?: Long.MAX_VALUE) > 30) return null
        return Observation(UUID.randomUUID().toString(), location.latitude, location.longitude,
            operator.take(80), technology ?: "Unknown", dbm, location.accuracy, iso(location.time))
    }
}

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION") // Support older CDMA handsets that still report registered cells.
suspend fun radio(context: Context, refreshCells: Boolean = false): Radio {
    val base = context.getSystemService(TelephonyManager::class.java) ?: return Radio(null, null, null)
    val manager = if (Build.VERSION.SDK_INT >= 30) {
        val id = SubscriptionManager.getActiveDataSubscriptionId()
        if (id >= 0) base.createForSubscriptionId(id) else base
    } else base
    val operator = runCatching { manager.networkOperatorName?.trim()?.takeIf { it.isNotBlank() } }.getOrNull()
    val updated = if (refreshCells && Build.VERSION.SDK_INT >= 29 &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
        withTimeoutOrNull(2_000) {
            suspendCancellableCoroutine<List<CellInfo>?> { continuation ->
                try {
                    manager.requestCellInfoUpdate(ContextCompat.getMainExecutor(context), object : TelephonyManager.CellInfoCallback() {
                        override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                            if (continuation.isActive) continuation.resume(cellInfo)
                        }
                        override fun onError(errorCode: Int, detail: Throwable?) {
                            if (continuation.isActive) continuation.resume(null)
                        }
                    })
                } catch (_: RuntimeException) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }
    } else null
    val serving = runCatching { (updated ?: manager.allCellInfo.orEmpty()).filter { it.isRegistered }
        .sortedWith(compareByDescending<CellInfo> {
            Build.VERSION.SDK_INT >= 28 && it.cellConnectionStatus == CellInfo.CONNECTION_PRIMARY_SERVING
        }.thenByDescending { it.timeStamp })
        .firstOrNull { (SystemClock.elapsedRealtimeNanos() - it.timeStamp) / 1_000_000_000 in 0..60 }
    }.getOrNull()
    val fromCell = when {
        Build.VERSION.SDK_INT >= 29 && serving is CellInfoNr -> "NR" to serving.cellSignalStrength.dbm
        serving is CellInfoLte -> "LTE" to serving.cellSignalStrength.dbm
        serving is CellInfoWcdma -> "WCDMA" to serving.cellSignalStrength.dbm
        serving is CellInfoGsm -> "GSM" to serving.cellSignalStrength.dbm
        serving is CellInfoCdma -> "CDMA" to serving.cellSignalStrength.dbm
        else -> null
    }
    val dbm = fromCell?.second?.takeIf { it in -160..-20 }
    val age = serving?.let { (SystemClock.elapsedRealtimeNanos() - it.timeStamp) / 1_000_000_000 }
    val quality = when {
        Build.VERSION.SDK_INT >= 29 && serving is CellInfoNr ->
            (serving.cellSignalStrength as? CellSignalStrengthNr)?.let { it.ssRsrp to it.ssRsrq }
        Build.VERSION.SDK_INT >= 26 && serving is CellInfoLte ->
            serving.cellSignalStrength.let { it.rsrp to it.rsrq }
        else -> null
    }
    return Radio(operator, fromCell?.first, dbm, age,
        quality?.first?.takeIf { it in -160..-40 }, quality?.second?.takeIf { it in -50..20 })
}
