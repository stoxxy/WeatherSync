package com.weathersync

import android.Manifest
import android.app.Instrumentation
import android.content.pm.PackageManager
import android.location.Location
import android.os.Bundle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.weathersync.utils.weather.LocationProblem
import com.weathersync.utils.weather.WeatherLocation
import com.weathersync.utils.weather.WeatherLocationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class DeviceWeatherLocationTest {
    private val args get() = InstrumentationRegistry.getArguments()

    @Before fun emulatorOnly() {
        assumeTrue(args.getString("emulatorWeatherLocation") == "true")
    }

    @Test fun readsAndroidLocationWithApproximatePermission() {
        val expectedLatitude = requireNotNull(args.getString("expectedLatitude")).toDouble()
        val expectedLongitude = requireNotNull(args.getString("expectedLongitude")).toDouble()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION))
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION))
        ActivityScenario.launch(MainActivity::class.java).use {
            val actual = runBlocking { GlobalContext.get().get<WeatherLocation>().getCoordinates() }
            val distance = FloatArray(1)
            Location.distanceBetween(expectedLatitude, expectedLongitude, actual.lat, actual.lon, distance)
            assertTrue("Android supplied a location ${distance[0].toInt()} metres from the emulator GPS point", distance[0] < 10_000f)
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\nApproximate location error: ${distance[0].toInt()} m\n")
            })
        }
    }

    @Test fun reportsDisabledSystemLocation() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val error = runCatching { runBlocking { GlobalContext.get().get<WeatherLocation>().getCoordinates() } }.exceptionOrNull()
            assertTrue("Expected a location error, got $error", error is WeatherLocationException)
            assertEquals(LocationProblem.DISABLED, (error as WeatherLocationException).problem)
        }
    }
}
