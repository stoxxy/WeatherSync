package com.weathersync.utils.weather

import android.Manifest
import android.app.Application
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class WeatherLocationTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager = requireNotNull(app.getSystemService(LocationManager::class.java))

    @Test fun newestRecentEnabledProviderWins() = runTest {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        shadowOf(manager).setLocationEnabled(true)
        shadowOf(manager).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadowOf(manager).setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        ShadowSystemClock.advanceBy(3, TimeUnit.MILLISECONDS)
        val now = SystemClock.elapsedRealtimeNanos()
        shadowOf(manager).setLastKnownLocation(LocationManager.NETWORK_PROVIDER, point("network", now - 2_000_000, 20.0))
        shadowOf(manager).setLastKnownLocation(LocationManager.GPS_PROVIDER, point("gps", now, 19.94))
        assertEquals(19.94, DeviceLocation(app).currentFix().longitude, 0.00001)
    }

    @Test fun noLocationPermissionStopsBeforeLocationLookup() = runTest {
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        shadowOf(manager).setLocationEnabled(true)
        val failure = runCatching { DeviceLocation(app).currentFix() }.exceptionOrNull()
        assertEquals(LocationProblem.PERMISSION, (failure as WeatherLocationException).problem)
    }

    @Test fun blankOrUnavailableGeocoderUsesLocalizedLabel() = runTest {
        for (failing in listOf(false, true)) {
            val client = LocationClient(
                currentFix = { point("gps", 1, 19.94) },
                lookupLocality = { if (failing) error("Geocoder unavailable") else "   " },
                currentLocationLabel = { "Bieżąca lokalizacja" }
            )
            assertEquals(Coordinates("Bieżąca lokalizacja", 50.06, 19.94), client.getCoordinates())
        }
    }

    @Test fun disabledSystemLocationIsReportedBeforeUsingACachedFix() = runTest {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        shadowOf(manager).setLocationEnabled(false)
        val failure = runCatching { DeviceLocation(app).currentFix() }.exceptionOrNull()
        assertEquals(LocationProblem.DISABLED, (failure as WeatherLocationException).problem)
    }

    @Test fun invalidFutureAndExpiredFixesAreRejected() {
        ShadowSystemClock.advanceBy(16, TimeUnit.MINUTES)
        val now = SystemClock.elapsedRealtimeNanos()
        assertFalse(isUsableWeatherFix(point("gps", now - TimeUnit.MINUTES.toNanos(16), 1.0)))
        assertFalse(isUsableWeatherFix(point("gps", now + 1_000_000_000, 1.0)))
        assertFalse(isUsableWeatherFix(point("gps", now, Double.NaN)))
        assertTrue(isUsableWeatherFix(point("gps", now, 0.0)))
    }

    @Test fun slowCityLookupStillReturnsTheActualCoordinates() = runTest {
        val client = LocationClient({ point("gps", 1, 19.94) }, { awaitCancellation() })
        assertEquals(Coordinates("Current location", 50.06, 19.94), client.getCoordinates())
    }

    @Test fun cancellingTheCallerAlsoCancelsLocationAcquisition() = runTest {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val client = LocationClient({
            started.complete(Unit)
            try { awaitCancellation() } finally { stopped.complete(Unit) }
        }, { error("Unexpected reverse geocode") })
        val caller = launch { client.getCoordinates() }
        started.await()
        caller.cancel()
        stopped.await()
        caller.join()
        assertTrue(caller.isCancelled)
    }

    private fun point(provider: String, elapsed: Long, lon: Double) = Location(provider).apply {
        latitude = 50.06
        longitude = lon
        elapsedRealtimeNanos = elapsed
    }
}
