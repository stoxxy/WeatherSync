package com.weathersync.di

import android.location.Geocoder
import androidx.room.Room
import com.google.android.gms.location.LocationServices
import com.google.firebase.auth.FirebaseAuth
import com.weathersync.BuildConfig
import com.weathersync.features.home.data.Coordinates
import com.weathersync.features.home.data.db.AccountHomeCache
import com.weathersync.features.home.data.db.HomeCache
import com.weathersync.features.home.data.db.AccountWeatherDB
import com.weathersync.features.home.data.db.HomeContext
import com.weathersync.features.activityPlanning.local.LocalPlannerStore
import com.weathersync.features.home.domain.HOME_ADVICE_VERSION
import com.weathersync.features.home.domain.HomeAIRepository
import com.weathersync.features.home.domain.HomeRepository
import com.weathersync.utils.weather.LocationClient
import com.weathersync.utils.weather.WeatherLocation
import com.weathersync.features.home.domain.WeatherUpdater
import com.weathersync.features.home.presentation.HomeViewModel
import com.weathersync.features.home.domain.CurrentWeatherRepository
import io.ktor.client.engine.cio.CIO
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module
import java.io.File
import java.time.Clock
import java.util.Locale

val homeModule = module {
    factory {
        val scope = get<HomeContext>()
        val start = scope.token()
        HomeViewModel(
            homeRepository = get(),
            analyticsManager = get(),
            nextUpdateTimeFormatter = get(),
            subscriptionInfoDatastore = get(),
            weatherUpdater = get(),
            isCurrent = { start != null && scope.token() == start }
        )
    }
    factory { HomeRepository(
        limitManager = get(),
        subscriptionManager = get(),
        currentWeatherRepository = get(),
        homeAIRepository = get()
    ) }
    factory { CurrentWeatherRepository(
        engine = CIO.create(),
        locationClient = get(),
        currentWeatherDAO = get(),
        weatherUnitsManager = get()
    ) }
    factory<WeatherLocation> {
        val context = androidContext()
        if (BuildConfig.DEBUG && File(context.noBackupFilesDir, "screenshot-location-wroclaw").isFile) {
            WeatherLocation { Coordinates("Wrocław, Poland", 51.1093, 17.0386) }
        } else {
            LocationClient(
                fusedLocationProviderClient = LocationServices.getFusedLocationProviderClient(context),
                geocoder = Geocoder(context, Locale.getDefault())
            )
        }
    }
    factory { HomeAIRepository(
        aiClientProvider = get(),
        currentWeatherDAO = get()
    ) }
    single {
        val auth = FirebaseAuth.getInstance()
        val model = get<LocalPlannerStore>()
        val prefs = androidContext().getSharedPreferences("home-unit-revisions", android.content.Context.MODE_PRIVATE)
        HomeContext {
            auth.currentUser?.uid?.let { uid ->
                listOf(uid, HOME_ADVICE_VERSION, Locale.getDefault().toLanguageTag(), prefs.getLong(uid, 0), model.modelRevision()).joinToString("|")
            }
        }
    }
    factory<HomeCache> {
        val context = get<HomeContext>()
        val owner = FirebaseAuth.getInstance().currentUser?.uid
        AccountHomeCache(get<AccountWeatherDB>().homeSnapshots(), owner) {
            context.token()?.takeIf { FirebaseAuth.getInstance().currentUser?.uid == owner }
        }
    }
    single { Room.databaseBuilder(androidContext(), AccountWeatherDB::class.java, "home_snapshots").build() }
    single { WeatherUpdater(clock = Clock.systemDefaultZone(), minutes = 60) }
}
