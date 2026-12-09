package com.weathersync.di

import android.text.format.DateFormat
import com.google.firebase.auth.FirebaseAuth
import com.weathersync.features.activityPlanning.local.SavedForecast
import java.time.Instant
import java.time.ZoneId
import com.google.ai.client.generativeai.GenerativeModel
import com.google.ai.client.generativeai.type.content
import com.google.ai.client.generativeai.type.generationConfig
import com.weathersync.BuildConfig
import com.weathersync.features.activityPlanning.domain.ActivityPlanningAIRepository
import com.weathersync.features.activityPlanning.domain.ActivityPlanningRepository
import com.weathersync.features.activityPlanning.ForecastRepository
import com.weathersync.features.activityPlanning.presentation.ActivityPlanningViewModel
import com.weathersync.features.activityPlanning.local.LocalPlannerStore
import com.weathersync.features.activityPlanning.local.LocalPlannerViewModel
import io.ktor.client.engine.cio.CIO
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

val activityPlanningModule = module {
    single { LocalPlannerStore(androidContext()) }
    factory { LocalPlannerViewModel(get(), get()) }
    factory {
        ActivityPlanningViewModel(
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
    ) }
    factory {
        val ai = get<com.weathersync.utils.ai.LocalWeatherAI>()
        val context = androidContext()
        ActivityPlanningAIRepository { activity, _, forecast ->
            ai.plan(activity, forecast, DateFormat.is24HourFormat(context))
        }
    }
    factory {
        val store = get<LocalPlannerStore>()
        ForecastRepository(
            engine = CIO.create(),
            locationClient = get(),
            weatherUnitsManager = get()
        ).apply {
            saveSnapshot = { data, days ->
                val owner = FirebaseAuth.getInstance().currentUser?.uid
                if (owner != null) store.saveForecast(SavedForecast(data, data.locality, ZoneId.systemDefault().id, Instant.now(), days, owner))
            }
        }
    }
}
private fun getGenerativeModel(): GenerativeModel =
    GenerativeModel(
        modelName = "gemini-1.5-flash-latest",
        apiKey = BuildConfig.GEMINI_API_KEY,
        generationConfig = generationConfig {
            maxOutputTokens = 800
        },
        systemInstruction = content { text(
            """
               """.trimMargin()
        ) }
    )
