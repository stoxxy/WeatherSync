package com.weathersync.features.home.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.weathersync.R
import com.weathersync.common.ui.UIText
import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.domain.HomeRepository
import com.weathersync.ui.HomeUIEvent
import com.weathersync.utils.AnalyticsManager
import com.weathersync.utils.CustomResult
import com.weathersync.utils.FirebaseEvent
import com.weathersync.utils.isInProgress
import com.weathersync.utils.subscription.IsSubscribed
import com.weathersync.utils.subscription.data.SubscriptionInfoDatastore
import com.weathersync.utils.weather.limits.Limit
import com.weathersync.utils.weather.limits.NextUpdateTimeFormatter
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class HomeViewModel(
    private val homeRepository: HomeRepository,
    private val analyticsManager: AnalyticsManager,
    private val nextUpdateTimeFormatter: NextUpdateTimeFormatter,
    subscriptionInfoDatastore: SubscriptionInfoDatastore,
    private val isCurrent: () -> Boolean = { true }
): ViewModel() {
    private val _uiState = MutableStateFlow(HomeUIState())
    val uiState = _uiState.asStateFlow()

    val showBannerAds = subscriptionInfoDatastore.isSubscribedFlow()
        .map { it?.not() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    private val _uiEvent = MutableSharedFlow<HomeUIEvent>()
    val uiEvent = _uiEvent.asSharedFlow()

    fun handleIntent(homeIntent: HomeIntent) {
        when (homeIntent) {
            is HomeIntent.GetCurrentWeather -> getCurrentWeather(false)
            is HomeIntent.RefreshCurrentWeather -> getCurrentWeather(true)
            is HomeIntent.NavigateToPremium -> viewModelScope.launch {
                _uiEvent.emit(HomeUIEvent.NavigateToPremium)
            }
        }
    }
    private fun getCurrentWeather(refresh: Boolean) {
        val updateMethod: (CustomResult) -> Unit = if (refresh) { res -> updateCurrentWeatherRefreshResult(res) }
        else { res -> updateCurrentWeatherFetchResult(res) }
        val currentResult = if (refresh) uiState.value.currentWeatherRefreshResult
        else uiState.value.currentWeatherFetchResult
        if (currentResult.isInProgress() || uiState.value.suggestionsGenerationResult.isInProgress() ||
            uiState.value.currentWeatherFetchResult.isInProgress() || uiState.value.currentWeatherRefreshResult.isInProgress()) return
        updateMethod(CustomResult.InProgress)
        viewModelScope.launch {
            try {
                if (!refresh && uiState.value.currentWeather == null) {
                    homeRepository.cachedSnapshot()?.let { (weather, suggestions) ->
                        if (!isCurrent()) return@launch
                        _uiState.update { it.copy(currentWeather = weather, suggestions = suggestions, showingSavedWeather = true) }
                    }
                }
                val isSubscribed = homeRepository.isSubscribed()

                val limit = homeRepository.calculateLimit(isSubscribed = isSubscribed, refresh = refresh)
                if (limit.isReached) analyticsManager.logEvent(FirebaseEvent.CURRENT_WEATHER_FETCH_LIMIT,
                    showInterstitialAd = null,
                    "next_update_time" to (limit.nextUpdateDateTime?.toString() ?: ""))
                val formattedNextUpdateTime = limit.nextUpdateDateTime?.let { nextUpdateTimeFormatter.format(it) }
                _uiState.update { it.copy(
                    limit = limit,
                    formattedNextUpdateTime = formattedNextUpdateTime) }

                val weather = homeRepository.getCurrentWeather(isLimitReached = limit.isReached)
                if (!isCurrent()) return@launch
                analyticsManager.logEvent(event = FirebaseEvent.FETCH_CURRENT_WEATHER,
                    showInterstitialAd = !isSubscribed,
                    "is_limit_reached" to limit.isReached.toString())
                _uiState.update { it.copy(currentWeather = weather, showingSavedWeather = limit.isReached,
                    suggestions = it.suggestions.takeIf { _ -> it.currentWeather == weather }) }

                updateMethod(CustomResult.Success)
                if (weather != null) generateSuggestions(
                    isLimitReached = limit.isReached,
                    isSubscribed = isSubscribed,
                    currentWeather = weather)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _uiEvent.emit(HomeUIEvent.ShowSnackbar(UIText.StringResource(R.string.could_not_fetch_current_weather)))
                analyticsManager.recordException(IllegalStateException(e.javaClass.simpleName), "Is refreshing: $refresh")
                updateMethod(CustomResult.Error)
            }
        }
    }
    private suspend fun generateSuggestions(
        isLimitReached: Boolean,
        isSubscribed: IsSubscribed,
        currentWeather: CurrentWeather) {
        _uiState.update { it.copy(suggestionsError = null) }
        updateSuggestionsGenerationResult(CustomResult.InProgress)
        try {
            val suggestions = homeRepository.generateSuggestions(
                isLimitReached = isLimitReached,
                isSubscribed = isSubscribed,
                currentWeather = currentWeather)
            if (!isCurrent()) return
            // add timestamp only if current weather fetch and suggestions generation are successful
            // and if the limit is not reached
            if (!isLimitReached) homeRepository.recordTimestamp()
            analyticsManager.logEvent(event = FirebaseEvent.GENERATE_SUGGESTIONS,
                showInterstitialAd = null,
                "is_limit_reached" to isLimitReached.toString())
            if (!isLimitReached) homeRepository.insertWeatherAndSuggestions(
                currentWeather = currentWeather,
                suggestions = suggestions)
            if (!isCurrent()) return
            _uiState.update { it.copy(suggestions = suggestions) }
            updateSuggestionsGenerationResult(CustomResult.Success)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            val message = com.weathersync.utils.ai.localErrorResource(e, R.string.could_not_generate_suggestions)
            _uiState.update { it.copy(suggestionsError = message) }
            _uiEvent.emit(HomeUIEvent.ShowSnackbar(UIText.StringResource(message)))
            analyticsManager.recordException(IllegalStateException(e.javaClass.simpleName))
            updateSuggestionsGenerationResult(CustomResult.Error)
        }
    }

    private fun updateCurrentWeatherRefreshResult(result: CustomResult) =
        _uiState.update { it.copy(currentWeatherRefreshResult = result) }
    private fun updateCurrentWeatherFetchResult(result: CustomResult) =
        _uiState.update { it.copy(currentWeatherFetchResult = result) }
    private fun updateSuggestionsGenerationResult(result: CustomResult) =
        _uiState.update { it.copy(suggestionsGenerationResult = result) }

}
data class HomeUIState(
    val currentWeather: CurrentWeather? = null,
    val showingSavedWeather: Boolean = false,
    val suggestionsError: Int? = null,
    val suggestions: Suggestions? = null,
    val limit: Limit = Limit(isReached = true),
    val formattedNextUpdateTime: String? = null,
    val currentWeatherRefreshResult: CustomResult = CustomResult.None,
    val currentWeatherFetchResult: CustomResult = CustomResult.None,
    val suggestionsGenerationResult: CustomResult = CustomResult.None
)
