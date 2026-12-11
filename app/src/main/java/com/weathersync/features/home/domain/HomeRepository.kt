package com.weathersync.features.home.domain

import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.utils.subscription.IsSubscribed
import com.weathersync.utils.subscription.SubscriptionManager
import com.weathersync.utils.weather.limits.GenerationType
import com.weathersync.utils.weather.limits.Limit
import com.weathersync.utils.weather.limits.LimitManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class HomeRepository(
    private val limitManager: LimitManager,
    private val subscriptionManager: SubscriptionManager,
    private val currentWeatherRepository: CurrentWeatherRepository,
    private val homeAIRepository: HomeAIRepository,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    suspend fun isSubscribed() = subscriptionManager.initBillingClient()
    suspend fun calculateLimit(isSubscribed: IsSubscribed,
                               refresh: Boolean): Limit = withContext(dispatcher) {
        limitManager.calculateLimit(
            isSubscribed = isSubscribed,
            generationType = GenerationType.CurrentWeather(refresh))
    }
    suspend fun recordTimestamp() = limitManager.recordTimestamp(GenerationType.CurrentWeather(null))

    suspend fun getCurrentWeather(isLimitReached: Boolean) =
        withContext(dispatcher) {
            currentWeatherRepository.getCurrentWeather(isLimitReached)
        }
    suspend fun cachedSnapshot() = withContext(dispatcher) { homeAIRepository.cachedSnapshot() }
    suspend fun insertWeatherAndSuggestions(
        currentWeather: CurrentWeather,
        suggestions: Suggestions) = withContext(dispatcher) {
        homeAIRepository.saveSnapshot(currentWeather, suggestions)
    }
    suspend fun generateSuggestions(
        isLimitReached: Boolean,
        isSubscribed: IsSubscribed,
        currentWeather: CurrentWeather,
        refresh: Boolean = false): HomeAdviceResult = withContext(dispatcher) {
        homeAIRepository.generateSuggestions(
            isLimitReached = isLimitReached,
            isSubscribed = isSubscribed,
            currentWeather = currentWeather,
            refresh = refresh)
    }
}
