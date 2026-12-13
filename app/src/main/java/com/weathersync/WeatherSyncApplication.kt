package com.weathersync

import android.app.Application
import com.weathersync.features.activityPlanning.ForecastRepository
import com.weathersync.features.activityPlanning.local.LocalPlannerStore
import com.weathersync.features.activityPlanning.presentation.ActivityPlanningViewModel
import com.weathersync.features.settings.data.SelectedWeatherUnits
import com.weathersync.features.settings.data.WeatherUnit
import com.weathersync.utils.ai.LocalWeatherAI
import com.weathersync.utils.weather.LocationClient
import com.weathersync.utils.weather.WeatherLocation
import io.ktor.client.engine.android.Android
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

class WeatherSyncApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@WeatherSyncApplication)
            modules(module {
                single { LocalPlannerStore(this@WeatherSyncApplication) }
                single { LocalWeatherAI(get()) }
                single<WeatherLocation> { LocationClient.create(this@WeatherSyncApplication) }
                single {
                    ForecastRepository(Android.create(), get<WeatherLocation>(), networkLogging = false) {
                        SelectedWeatherUnits(
                            WeatherUnit.Temperature.Celsius,
                            WeatherUnit.WindSpeed.KMH,
                            WeatherUnit.Visibility.Kilometers
                        )
                    }
                }
                viewModel { ActivityPlanningViewModel(get(), get(), get()) }
            })
        }
    }
}
