package com.weathersync.di

import androidx.room.Room
import com.google.firebase.auth.FirebaseAuth
import com.weathersync.features.home.data.ObservationArea
import com.weathersync.features.home.data.db.AccountHomeCache
import com.weathersync.utils.weather.DeviceLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import java.time.Clock
import java.util.Locale

val homeModule = module {
    factory {
        val scope = get<HomeContext>()
        val start = scope.token()
        val location = DeviceLocation(androidContext())
        HomeViewModel(
            homeRepository = get(),
            analyticsManager = get(),
            nextUpdateTimeFormatter = get(),
            subscriptionInfoDatastore = get(),
            weatherUpdater = get(),
            isCurrent = { start != null && scope.token() == start },
            recentArea = {
                withContext(Dispatchers.IO) {
                    location.recentFix()?.let { ObservationArea.from(it.latitude, it.longitude) }
                }
            }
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
    factory<WeatherLocation> { LocationClient.create(androidContext()) }
    factory { HomeAIRepository(
        aiClientProvider = get(),
        currentWeatherDAO = get()
    ) }
    single {
        val auth = FirebaseAuth.getInstance()
        val model = get<LocalPlannerStore>()
        val prefs = androidContext().getSharedPreferences("home-unit-revisions", android.content.Context.MODE_PRIVATE)
        HomeContext(model.modelRevisions) {
            auth.currentUser?.uid?.let { uid ->
                HomeContext.key(uid, HOME_ADVICE_VERSION, Locale.getDefault().toLanguageTag(),
                    prefs.getLong(uid, 0), model.modelRevisions.value)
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
    single { WeatherUpdater(clock = Clock.systemDefaultZone(), minutes = 120) }
}
