package com.weathersync.features.activityPlanning.local

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Surface
import com.weathersync.features.activityPlanning.ForecastRepository
import com.weathersync.features.activityPlanning.presentation.ui.ActivityPlanningScreen
import com.weathersync.features.settings.data.SelectedWeatherUnits
import com.weathersync.features.settings.data.WeatherUnit
import com.weathersync.ui.theme.WeatherSyncTheme
import com.weathersync.utils.weather.LocationClient
import io.ktor.client.engine.android.Android
import org.koin.core.context.startKoin
import org.koin.dsl.module

class DemoApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        startKoin {
            modules(module {
                single { LocalPlannerStore(this@DemoApplication) }
                single {
                    val location = LocationClient.create(this@DemoApplication)
                    ForecastRepository(Android.create(), location, networkLogging = false) {
                        SelectedWeatherUnits(
                            WeatherUnit.Temperature.Celsius,
                            WeatherUnit.WindSpeed.KMH,
                            WeatherUnit.Visibility.Kilometers
                        )
                    }
                }
                factory { LocalPlannerViewModel(get(), get()) }
            })
        }
    }
}

class DemoActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            WeatherSyncTheme {
                Surface { ActivityPlanningScreen() }
            }
        }
    }
}
