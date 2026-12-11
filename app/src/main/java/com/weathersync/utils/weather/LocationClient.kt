package com.weathersync.utils.weather

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.os.Build
import com.weathersync.features.home.data.Coordinates
import java.util.Locale
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

fun interface WeatherLocation {
    suspend fun getCoordinates(): Coordinates
}

class LocationClient internal constructor(
    private val currentFix: suspend () -> Location,
    private val lookupLocality: suspend (Location) -> String?
) : WeatherLocation {
    override suspend fun getCoordinates(): Coordinates {
        val fix = currentFix()
        // The forecast needs the coordinates. Reverse geocoding only supplies a display label.
        val locality = try {
            withTimeoutOrNull(1_500L) { lookupLocality(fix) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return Coordinates(locality ?: "Current location", fix.latitude, fix.longitude)
    }

    companion object {
        fun create(context: Context): LocationClient {
            val app = context.applicationContext
            val device = DeviceLocation(app)
            val geocoder = Geocoder(app, Locale.getDefault())
            return LocationClient(device::currentFix) { fix -> geocoder.locality(fix) }
        }
    }
}

// Older Android releases only expose blocking reverse geocoding. A busy service must not
// block another forecast or accumulate workers if it fails to respond to interruption.
private val legacyGeocoder = ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, SynchronousQueue())

@Suppress("DEPRECATION")
private suspend fun Geocoder.locality(fix: Location): String? {
    val address = suspendCancellableCoroutine<Address?> { continuation ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getFromLocation(fix.latitude, fix.longitude, 1, object : Geocoder.GeocodeListener {
                override fun onGeocode(addresses: MutableList<Address>) {
                    continuation.resume(addresses.firstOrNull())
                }
                override fun onError(errorMessage: String?) {
                    continuation.resume(null)
                }
            })
        } else {
            val lookup = legacyGeocoder.submit {
                val result = try {
                    getFromLocation(fix.latitude, fix.longitude, 1)?.firstOrNull()
                } catch (_: Exception) {
                    null
                }
                continuation.resume(result)
            }
            continuation.invokeOnCancellation { lookup.cancel(true) }
        }
    } ?: return null
    val place = address.locality ?: address.subLocality ?: address.adminArea
    return listOfNotNull(place, address.countryName).joinToString(", ").ifBlank { null }
}
