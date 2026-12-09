package com.weathersync.features.settings

import com.google.firebase.auth.FirebaseAuth
import com.weathersync.features.settings.data.Dark
import com.weathersync.features.settings.data.ThemeManager
import com.weathersync.features.settings.data.WeatherUnit
import com.weathersync.utils.weather.WeatherUnitsManager

class SettingsRepository(
    private val auth: FirebaseAuth,
    private val themeManager: ThemeManager,
    private val weatherUnitsManager: WeatherUnitsManager,
    private val unitsChanged: (String) -> Unit = {}
) {
    suspend fun setTheme(dark: Dark) = themeManager.setTheme(dark)
    fun themeFlow(isDarkByDefault: Dark) = themeManager.themeFlow(isDarkByDefault)

    suspend fun setWeatherUnit(unit: WeatherUnit) {
        val owner = auth.currentUser?.uid
        weatherUnitsManager.setUnit(unit)
        owner?.let(unitsChanged)
    }
    suspend fun getUnits() = weatherUnitsManager.getUnits()
    fun signOut() = auth.signOut()
}