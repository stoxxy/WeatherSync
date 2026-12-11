package com.weathersync.utils.weather

import android.annotation.SuppressLint
import android.location.Geocoder
import android.location.Location
import android.os.Looper
import android.os.SystemClock
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.Priority
import com.weathersync.features.home.data.Coordinates
import com.weathersync.utils.LocationRequestException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class LocationTimeoutException : Exception("Timed out waiting for a location fix")

fun interface WeatherLocation {
    suspend fun getCoordinates(): Coordinates
}

class LocationClient(
    private val fusedLocationProviderClient: FusedLocationProviderClient,
    private val geocoder: Geocoder,
    private val geocodingDispatcher: CoroutineDispatcher = Dispatchers.IO
) : WeatherLocation {
    @SuppressLint("MissingPermission")
    override suspend fun getCoordinates(): Coordinates {
        val location = withTimeoutOrNull(30_000L) { getLocation() } ?: throw LocationTimeoutException()
        val locality = withContext(geocodingDispatcher) { getLocality(location) }
        return Coordinates(
            locality = locality,
            lat = location.latitude,
            lon = location.longitude
        )
    }

    @SuppressLint("MissingPermission")
    private suspend fun getLocation(): Location = suspendCancellableCoroutine { continuation ->
        fusedLocationProviderClient.lastLocation
            .addOnSuccessListener { location ->
                if (!continuation.isActive) return@addOnSuccessListener
                if (location != null && isRecentLocation(location)) {
                    resume(continuation, location)
                } else {
                    try {
                        requestUpToDateLocation(continuation)
                    } catch (error: Exception) {
                        resumeWithException(continuation, error)
                    }
                }
            }
            .addOnFailureListener { error -> resumeWithException(continuation, error) }
    }

    @SuppressLint("MissingPermission")
    private fun requestUpToDateLocation(continuation: CancellableContinuation<Location>) {
        val locationRequest = LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 5000)
            .setMaxUpdates(1)
            .build()
        val callback = object: LocationCallback() {
            override fun onLocationResult(locationResult: LocationResult) {
                fusedLocationProviderClient.removeLocationUpdates(this)
                val newLocation = locationResult.lastLocation
                if (newLocation != null && hasValidCoordinates(newLocation)) {
                    resume(continuation, newLocation)
                } else {
                    resumeWithException(
                        continuation,
                        LocationRequestException(
                            "Unable to fetch up-to-date location: location is null. Location result: $locationResult"
                        )
                    )
                }
            }
        }
        continuation.invokeOnCancellation {
            fusedLocationProviderClient.removeLocationUpdates(callback)
        }
        fusedLocationProviderClient.requestLocationUpdates(
            locationRequest,
            callback,
            Looper.getMainLooper()
        ).addOnFailureListener { error ->
            fusedLocationProviderClient.removeLocationUpdates(callback)
            resumeWithException(continuation, error)
        }
    }

    private fun resume(continuation: CancellableContinuation<Location>, location: Location) {
        if (continuation.isActive) continuation.resume(location)
    }

    private fun resumeWithException(
        continuation: CancellableContinuation<Location>,
        error: Throwable
    ) {
        if (continuation.isActive) continuation.resumeWithException(error)
    }

    private fun isRecentLocation(location: Location): Boolean {
        if (!hasValidCoordinates(location) || location.elapsedRealtimeNanos <= 0L) return false
        val ageNanos = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
        return ageNanos in 0..MAX_CACHED_LOCATION_AGE_NANOS
    }

    private fun hasValidCoordinates(location: Location): Boolean =
        location.latitude.isFinite() &&
            location.longitude.isFinite() &&
            location.latitude in -90.0..90.0 &&
            location.longitude in -180.0..180.0

    private fun getLocality(location: Location): String {
        return runCatching {
            val address = geocoder.getFromLocation(location.latitude, location.longitude, 1)
                ?.firstOrNull() ?: return@runCatching "Current location"
            // locality - city name, subLocality - district/neighborhood, adminArea - state/province
            val additionalInfo = address.locality ?: address.subLocality ?: address.adminArea
            listOfNotNull(additionalInfo, address.countryName).joinToString(", ")
                .ifBlank { "Current location" }
        }.getOrDefault("Current location")
    }

    private companion object {
        val MAX_CACHED_LOCATION_AGE_NANOS: Long = TimeUnit.MINUTES.toNanos(15)
    }
}
