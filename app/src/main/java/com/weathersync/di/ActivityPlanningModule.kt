package com.weathersync.di

import android.text.format.DateFormat
import com.google.firebase.auth.FirebaseAuth
import com.weathersync.features.activityPlanning.local.SavedForecast
import com.weathersync.features.home.data.db.HomeContext
import com.weathersync.features.home.data.ObservationArea
import com.weathersync.utils.weather.DeviceLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import com.weathersync.features.activityPlanning.domain.ActivityPlanningAIRepository
import com.weathersync.features.activityPlanning.domain.ActivityPlanningRepository
import com.weathersync.features.activityPlanning.ForecastRepository
import com.weathersync.features.activityPlanning.presentation.ActivityPlanningViewModel
import com.weathersync.features.activityPlanning.presentation.PlanArchive
import com.weathersync.features.activityPlanning.local.LocalPlannerStore
import com.weathersync.features.activityPlanning.local.LocalPlannerViewModel
import io.ktor.client.engine.cio.CIO
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

val activityPlanningModule = module {
    single { LocalPlannerStore(androidContext()) }
    factory { LocalPlannerViewModel(get(), get()) }
    factory {
        val auth = FirebaseAuth.getInstance()
        val owner = auth.currentUser?.uid
        val context = get<HomeContext>()
        val app = androidContext()
        val location = DeviceLocation(app)
        ActivityPlanningViewModel(
            archive = owner?.let { PlanArchive(app.noBackupFilesDir, it) },
            recentArea = {
                withContext(Dispatchers.IO) {
                    location.recentFix()?.let { ObservationArea.from(it.latitude, it.longitude) }
                }
            },
            contextKey = {
                context.token()?.let { "$it|${ZoneId.systemDefault().id}|${DateFormat.is24HourFormat(app)}" }
            },
            modelRevisions = context.modelRevisions,
            isCurrent = { owner != null && owner == auth.currentUser?.uid },
            activityPlanningRepository = get(),
            analyticsManager = get(),
            nextUpdateTimeFormatter = get(),
            subscriptionInfoDatastore = get()
        )
    }
    factory {
        val store = get<LocalPlannerStore>()
        ActivityPlanningRepository(
            limitManager = get(),
            subscriptionManager = get(),
            forecastRepository = get(),
            activityPlanningGeminiRepository = get(),
            cached = { days -> store.savedPlan(days, FirebaseAuth.getInstance().currentUser?.uid) }
        )
    }
    factory {
        val ai = get<com.weathersync.utils.ai.LocalWeatherAI>()
        val context = androidContext()
        ActivityPlanningAIRepository { activity, _, forecast, constraints ->
            ai.plan(activity, forecast, DateFormat.is24HourFormat(context), constraints)
        }
    }
    factory {
        val store = get<LocalPlannerStore>()
        val auth = FirebaseAuth.getInstance()
        val owner = auth.currentUser?.uid
        ForecastRepository(
            engine = CIO.create(),
            locationClient = get(),
            weatherUnitsManager = get()
        ).apply {
            saveSnapshot = { data, days ->
                if (owner != null && auth.currentUser?.uid == owner) store.saveForecast(SavedForecast(data, data.locality, ZoneId.systemDefault().id, Instant.now(), days, owner))
            }
        }
    }
}
