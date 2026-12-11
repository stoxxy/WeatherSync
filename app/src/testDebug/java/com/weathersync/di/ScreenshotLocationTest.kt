package com.weathersync.di

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.weathersync.features.home.data.Coordinates
import com.weathersync.utils.weather.LocationClient
import com.weathersync.utils.weather.WeatherLocation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.koinApplication
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ScreenshotLocationTest {
    @Test
    fun screenshotLocationWorksWithoutAGpsFixAndDeviceLocationCanBeRestored() = runTest {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val marker = File(context.noBackupFilesDir, "screenshot-location-wroclaw")
        val dependencies = koinApplication {
            androidContext(context)
            modules(homeModule)
        }
        try {
            assertTrue(dependencies.koin.get<WeatherLocation>() is LocationClient)
            assertTrue(marker.createNewFile())
            assertEquals(
                Coordinates("Wrocław, Poland", 51.1093, 17.0386),
                dependencies.koin.get<WeatherLocation>().getCoordinates()
            )
            assertTrue(marker.delete())
            assertTrue(dependencies.koin.get<WeatherLocation>() is LocationClient)
        } finally {
            marker.delete()
            dependencies.close()
        }
    }
}
