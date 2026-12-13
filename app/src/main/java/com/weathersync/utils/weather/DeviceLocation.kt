package com.weathersync.utils.weather

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.weathersync.R
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal enum class LocationProblem(val messageId: Int) {
    PERMISSION(R.string.weather_location_permission),
    DISABLED(R.string.weather_location_disabled),
    NO_FIX(R.string.weather_location_no_fix)
}

internal class WeatherLocationException(val problem: LocationProblem, message: String) : Exception(message)

private const val FIX_TIMEOUT_MS = 20_000L
private const val MAX_FIX_AGE_MS = 15 * 60_000L

internal class DeviceLocation(private val context: Context) {
    private val manager = requireNotNull(context.getSystemService(LocationManager::class.java))
    private val callbacks = ContextCompat.getMainExecutor(context)

    private fun providers() = manager.getProviders(true).filter {
        it == LocationManager.NETWORK_PROVIDER || it == LocationManager.GPS_PROVIDER ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it == LocationManager.FUSED_PROVIDER)
    }

    // A Home cache hit must not start GPS, reverse geocoding or a network request.
    @SuppressLint("MissingPermission")
    fun recentFix(): Location? {
        checkLocationAccess()
        return providers().mapNotNull { provider ->
            availableLocation { manager.getLastKnownLocation(provider) }
        }.filter(::isUsableWeatherFix).maxByOrNull { it.elapsedRealtimeNanos }
    }

    @SuppressLint("MissingPermission")
    suspend fun currentFix(): Location {
        recentFix()?.let { return it }
        val providers = providers()

        val fix = withTimeoutOrNull(FIX_TIMEOUT_MS) {
            channelFlow<Location> {
                providers.forEach { provider ->
                    launch { availableLocation { platformFix(provider) }?.let { send(it) } }
                }
                launch { availableLocation { playServicesFix() }?.let { send(it) } }
            }.firstOrNull(::isUsableWeatherFix)
        }
        if (fix != null) return fix
        // A permission or the system setting can change while a request is pending.
        checkLocationAccess()
        throw failure(LocationProblem.NO_FIX)
    }

    private fun checkLocationAccess() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED) throw failure(LocationProblem.PERMISSION)
        if (!manager.isLocationEnabled) throw failure(LocationProblem.DISABLED)
    }

    private fun failure(problem: LocationProblem) =
        WeatherLocationException(problem, context.getString(problem.messageId))

    @SuppressLint("MissingPermission")
    private suspend fun platformFix(provider: String): Location? =
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            LocationManagerCompat.getCurrentLocation(manager, provider, signal, callbacks) { fix ->
                continuation.resume(fix)
            }
        }

    @SuppressLint("MissingPermission")
    private suspend fun playServicesFix(): Location? {
        val request = CurrentLocationRequest.Builder()
            .setPriority(Priority.PRIORITY_BALANCED_POWER_ACCURACY)
            .setMaxUpdateAgeMillis(MAX_FIX_AGE_MS)
            .setDurationMillis(FIX_TIMEOUT_MS)
            .build()
        return suspendCancellableCoroutine { continuation ->
            val token = CancellationTokenSource()
            continuation.invokeOnCancellation { token.cancel() }
            LocationServices.getFusedLocationProviderClient(context)
                .getCurrentLocation(request, token.token)
                .addOnCompleteListener(callbacks) { task ->
                    continuation.resume(if (task.isSuccessful) task.result else null)
                }
        }
    }
}

// Provider availability can change between enumeration and registration. Older releases
// also restrict some individual providers when the app holds only approximate permission.
private inline fun availableLocation(read: () -> Location?): Location? = try {
    read()
} catch (_: SecurityException) {
    null
} catch (_: IllegalArgumentException) {
    null
}

internal fun isUsableWeatherFix(fix: Location): Boolean {
    val ageNanos = SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos
    return fix.latitude in -90.0..90.0 && fix.longitude in -180.0..180.0 &&
        fix.elapsedRealtimeNanos > 0 && ageNanos in 0..(MAX_FIX_AGE_MS * 1_000_000L)
}
