package com.weathersync.di

import com.google.firebase.auth.ktx.auth
import com.google.firebase.ktx.Firebase
import com.weathersync.features.settings.SettingsRepository
import com.weathersync.features.settings.data.ThemeManager
import com.weathersync.features.settings.data.themeDatastore
import com.weathersync.features.settings.presentation.SettingsViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

val settingsModule = module {
    single { ThemeManager(dataStore = androidContext().themeDatastore) }
    factory {
        val prefs = androidContext().getSharedPreferences("home-unit-revisions", android.content.Context.MODE_PRIVATE)
        SettingsRepository(
        auth = Firebase.auth,
        themeManager = get(),
        weatherUnitsManager = get(),
        unitsChanged = { uid -> prefs.edit().putLong(uid, System.currentTimeMillis()).apply() })
    }
    factory {
        val store = get<com.weathersync.features.activityPlanning.local.LocalPlannerStore>()
        SettingsViewModel(settingsRepository = get(), analyticsManager = get(),
            hasLocalModel = store::hasModel, importLocalModel = store::importModel)
    }
}
