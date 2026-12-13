package com.weathersync.features.home.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.firestore.FirebaseFirestoreException
import com.weathersync.R
import com.weathersync.common.ui.UIText
import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.ObservationArea
import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.data.db.CachedHome
import com.weathersync.features.home.data.hasAdvice
import com.weathersync.features.home.data.hasCompleteAdvice
import com.weathersync.features.home.data.tipCount
import com.weathersync.features.home.domain.HomeRepository
import com.weathersync.features.home.domain.InvalidHomeAdvice
import com.weathersync.features.home.domain.WeatherUpdater
import com.weathersync.ui.HomeUIEvent
import com.weathersync.utils.AnalyticsManager
import com.weathersync.utils.CustomResult
import com.weathersync.utils.FirebaseEvent
import com.weathersync.utils.subscription.IsSubscribed
import com.weathersync.utils.subscription.data.SubscriptionInfoDatastore
import com.weathersync.utils.weather.WeatherLocationException
import com.weathersync.utils.weather.limits.Limit
import com.weathersync.utils.weather.limits.NextUpdateTimeFormatter
import io.ktor.client.plugins.ResponseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class HomeViewModel(
    private val homeRepository: HomeRepository,
    private val analyticsManager: AnalyticsManager,
    private val nextUpdateTimeFormatter: NextUpdateTimeFormatter,
    subscriptionInfoDatastore: SubscriptionInfoDatastore,
    private val weatherUpdater: WeatherUpdater,
    private val isCurrent: () -> Boolean = { true },
    private val recentArea: suspend () -> ObservationArea? = { null }
): ViewModel() {
    private var refreshJob: Job? = null
    private var savedOnlyJob: Job? = null
    private val _uiState = MutableStateFlow(HomeUIState())
    val uiState = _uiState.asStateFlow()

    val showBannerAds = subscriptionInfoDatastore.isSubscribedFlow()
        .map { it?.not() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    private val _uiEvent = MutableSharedFlow<HomeUIEvent>(extraBufferCapacity = 1)
    val uiEvent = _uiEvent.asSharedFlow()

    fun handleIntent(homeIntent: HomeIntent) {
        when (homeIntent) {
            is HomeIntent.ReadSavedWeather -> openSavedWeather()
            is HomeIntent.GetCurrentWeather -> getCurrentWeather(false)
            is HomeIntent.RefreshCurrentWeather -> getCurrentWeather(true)
            is HomeIntent.NavigateToPremium -> viewModelScope.launch {
                _uiEvent.emit(HomeUIEvent.NavigateToPremium)
            }
        }
    }
    private fun CurrentWeather?.isFresh() = this?.time?.let(weatherUpdater::isLocalWeatherFresh) == true

    // Keep the dated observation readable offline, even when its advice has expired.
    private fun HomeUIState.withSavedWeather(saved: CachedHome?): HomeUIState {
        val weather = saved?.weather ?: currentWeather
        val cached = if (saved != null) saved.suggestions else suggestions
        return copy(currentWeather = weather, showingSavedWeather = weather != null)
            .withAdvice(cached?.takeIf { weather.isFresh() && it.hasAdvice() })
    }

    // Reading saved weather must also work if location permission has since been revoked.
    private fun openSavedWeather() {
        if (refreshJob?.isActive == true || savedOnlyJob?.isActive == true || !isCurrent()) return
        savedOnlyJob = viewModelScope.launch {
            val saved = readSavedWeather()
            if (!isCurrent()) return@launch
            _uiState.update { state ->
                state.withSavedWeather(saved).copy(
                    currentWeatherFetchResult = CustomResult.Success,
                    weatherIssue = WeatherLoadIssue(WeatherLoadStage.LiveObservation,
                        "LOCATION_PERMISSION", R.string.weather_location_permission)
                )
            }
        }
    }

    private fun getCurrentWeather(refresh: Boolean) {
        if (refreshJob?.isActive == true || !isCurrent()) return
        savedOnlyJob?.cancel()
        // Publish the job before running any code on Main.immediate, including synchronous cache hits.
        refreshJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                loadWeather(refresh)
            } finally {
                if (!isCurrent()) _uiState.value = HomeUIState(currentWeatherFetchResult = CustomResult.Error)
            }
        }
        refreshJob?.start()
    }

    private suspend fun hasMoved(weather: CurrentWeather?): Boolean {
        val area = weather?.area ?: return false
        val fix = try {
            recentArea()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        // A missing GPS fix is not evidence that a different location is current.
        return fix != null && area.differsFrom(fix)
    }

    private fun reportMove() {
        _uiState.value = HomeUIState(
            currentWeatherFetchResult = CustomResult.Error,
            weatherIssue = WeatherLoadIssue(WeatherLoadStage.SavedObservation,
                "AREA_CHANGED", R.string.home_location_changed)
        )
    }

    // A user can move while a weather request or the model is running. Check the
    // last known fix again before publishing either a full or a partial result.
    private suspend fun matchesCurrentArea(weather: CurrentWeather): Boolean {
        if (!isCurrent()) return false
        val moved = hasMoved(weather)
        if (!isCurrent()) return false
        if (moved) reportMove()
        return !moved
    }

    // The automatic cooldown begins at generation, which can be later than observation.
    // A cached row can also cross the age limit while the model is running.
    private fun savedWeatherExpired(weather: CurrentWeather): Boolean {
        if (!_uiState.value.showingSavedWeather || weather.isFresh()) return false
        _uiState.update { it.withAdvice(null).copy(
            weatherIssue = WeatherLoadIssue(WeatherLoadStage.SavedObservation,
                "OBSERVATION_EXPIRED", R.string.home_observation_expired)
        ) }
        return true
    }

    private suspend fun loadWeather(refresh: Boolean) {
        val updateMethod = if (refresh) ::updateCurrentWeatherRefreshResult else ::updateCurrentWeatherFetchResult
        val visible = _uiState.value
        val visibleFresh = visible.currentWeather.isFresh()
        if (!refresh && visibleFresh && visible.suggestions.hasAdvice() && visible.weatherIssue == null) {
            if (hasMoved(visible.currentWeather)) reportMove()
            return
        }
        _uiState.update {
            it.copy(weatherIssue = null, suggestionsError = null, formattedNextUpdateTime = null,
                suggestions = it.suggestions.takeIf { visibleFresh },
                suggestionsGenerationResult = if (visibleFresh) it.suggestionsGenerationResult else CustomResult.None)
        }
        updateMethod(CustomResult.InProgress)
        val snapshot = if (!refresh) readSavedWeather() else null
        val moved = hasMoved(snapshot?.weather ?: visible.currentWeather)
        if (!isCurrent()) return
        val fresh = snapshot?.weather.isFresh()
        if (moved) {
            // Respect the automatic cooldown, but never attach yesterday's place to today's tips.
            if (fresh) {
                reportMove()
                return
            }
            _uiState.update { it.copy(currentWeather = null, suggestions = null, showingSavedWeather = false) }
        } else if (snapshot != null) {
            _uiState.update { it.withSavedWeather(snapshot) }
            if (_uiState.value.suggestions.hasAdvice()) {
                updateMethod(CustomResult.Success)
                return
            }
        }

        var stage = WeatherLoadStage.Subscription
        val result = try {
            val subscribed = withTimeoutOrNull(5_000) { homeRepository.isSubscribed() }
                ?: throw IllegalStateException("Billing timeout")
            stage = WeatherLoadStage.Allowance
            val limit = homeRepository.calculateLimit(isSubscribed = subscribed, refresh = refresh)
            if (!isCurrent()) return
            _uiState.update { it.copy(limit = limit,
                formattedNextUpdateTime = limit.nextUpdateDateTime?.let(nextUpdateTimeFormatter::format)) }
            val reuse = limit.isReached || fresh
            stage = if (reuse) WeatherLoadStage.SavedObservation else WeatherLoadStage.LiveObservation
            if (reuse && moved) {
                reportMove()
                return
            }
            val weather = homeRepository.getCurrentWeather(isLimitReached = reuse)
            WeatherLoad(weather, subscribed, limit, reuse)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (!isCurrent()) return
            val code = when (e) {
                is WeatherLocationException -> "LOCATION_${e.problem.name}"
                is FirebaseFirestoreException -> e.code.name
                is ResponseException -> "HTTP_${e.response.status.value}"
                else -> e.javaClass.simpleName
            }
            val message = (e as? WeatherLocationException)?.problem?.messageId ?: stage.message
            _uiState.update { it.copy(weatherIssue = WeatherLoadIssue(stage, code, message),
                showingSavedWeather = it.currentWeather != null) }
            updateMethod(CustomResult.Error)
            logHomeFailure(stage.name, e, code)
            return
        }

        if (!isCurrent()) return
        val (weather, subscribed, limit, fromCache) = result
        if (weather != null && !matchesCurrentArea(weather)) return
        _uiState.update { previous ->
            previous.copy(
                currentWeather = weather,
                showingSavedWeather = weather != null && fromCache,
                suggestions = previous.suggestions.takeIf { previous.currentWeather == weather }
            )
        }
        if (!refresh) updateMethod(CustomResult.Success)
        viewModelScope.launch {
            if (!isCurrent()) return@launch
            homeSideEffect("weather_analytics") {
                if (limit.isReached) analyticsManager.logEvent(FirebaseEvent.CURRENT_WEATHER_FETCH_LIMIT,
                    showInterstitialAd = null, "next_update_time" to (limit.nextUpdateDateTime?.toString() ?: ""))
                analyticsManager.logEvent(FirebaseEvent.FETCH_CURRENT_WEATHER, showInterstitialAd = !subscribed,
                    "is_limit_reached" to limit.isReached.toString())
            }
        }
        if (weather != null && isCurrent() && !savedWeatherExpired(weather)) {
            generateSuggestions(limit.isReached, subscribed, weather, refresh)
        }
        if (refresh && isCurrent() && _uiState.value.weatherIssue == null) updateMethod(CustomResult.Success)
    }

    private suspend fun readSavedWeather() = try {
        homeRepository.cachedSnapshot()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        logHomeFailure("cache_read", e)
        null
    }

    private data class WeatherLoad(
        val weather: CurrentWeather?,
        val subscribed: Boolean,
        val limit: Limit,
        val fromCache: Boolean
    )

    private suspend fun generateSuggestions(
        isLimitReached: Boolean,
        isSubscribed: IsSubscribed,
        currentWeather: CurrentWeather,
        refresh: Boolean) {
        _uiState.update { it.copy(suggestionsError = null, suggestionsGenerationResult = CustomResult.InProgress) }
        val outcome = try {
            homeRepository.generateSuggestions(isLimitReached, isSubscribed, currentWeather, refresh)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (!matchesCurrentArea(currentWeather) || savedWeatherExpired(currentWeather)) return
            val partial = (e as? InvalidHomeAdvice)?.accepted
            val message = when {
                partial != null && partial.tipCount() > 0 -> R.string.local_partial_home_advice
                e is InvalidHomeAdvice -> R.string.local_invalid_home_advice
                else -> com.weathersync.utils.ai.localErrorResource(e, R.string.could_not_generate_suggestions)
            }
            _uiState.update { state ->
                state.copy(suggestions = partial?.takeIf { it.hasAdvice() } ?: state.suggestions, suggestionsError = message,
                    suggestionsGenerationResult = CustomResult.Error)
            }
            if (partial != null && partial.hasAdvice() && !isLimitReached) persistGeneratedAdvice(currentWeather, partial)
            logHomeFailure("generate", e)
            _uiEvent.emit(HomeUIEvent.ShowSnackbar(UIText.StringResource(message)))
            return
        }
        if (!matchesCurrentArea(currentWeather) || savedWeatherExpired(currentWeather)) return
        _uiState.update { it.withAdvice(outcome.suggestions) }
        if (outcome.generated) persistGeneratedAdvice(currentWeather, outcome.suggestions)
    }

    private fun HomeUIState.withAdvice(advice: Suggestions?): HomeUIState {
        val partial = advice.hasAdvice() && !advice.hasCompleteAdvice()
        return copy(suggestions = advice,
            suggestionsError = if (partial) R.string.local_partial_home_advice else null,
            suggestionsGenerationResult = when {
                advice == null -> CustomResult.None
                partial -> CustomResult.Error
                else -> CustomResult.Success
            })
    }

    private suspend fun persistGeneratedAdvice(currentWeather: CurrentWeather, suggestions: Suggestions) {
        homeSideEffect("cache") { homeRepository.insertWeatherAndSuggestions(currentWeather, suggestions) }
        if (!isCurrent()) return
        // The user can read the cached result and request another refresh without waiting for Firestore.
        viewModelScope.launch {
            if (!isCurrent()) return@launch
            homeSideEffect("timestamp") {
                check(withTimeoutOrNull(5_000) { homeRepository.recordTimestamp(); true } == true) {
                    "Home update timestamp write timed out"
                }
            }
            if (!isCurrent()) return@launch
            homeSideEffect("analytics") {
                analyticsManager.logEvent(event = FirebaseEvent.GENERATE_SUGGESTIONS, showInterstitialAd = null,
                    "is_limit_reached" to false.toString())
            }
        }
    }

    private suspend fun homeSideEffect(stage: String, action: suspend () -> Unit) {
        try {
            action()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logHomeFailure(stage, e)
        }
    }

    private fun logHomeFailure(stage: String, e: Exception, code: String? = null) {
        val category = code ?: (e as? InvalidHomeAdvice)?.message ?: e.javaClass.simpleName
        if (com.weathersync.BuildConfig.DEBUG) android.util.Log.w("WeatherSyncAI", "home stage=$stage issue=$category")
        try {
            analyticsManager.recordException(IllegalStateException(e.javaClass.simpleName), "home stage=$stage issue=$category")
        } catch (_: Exception) {
            // Diagnostics must not turn a recoverable failure into a crash.
        }
    }

    private fun updateCurrentWeatherRefreshResult(result: CustomResult) =
        _uiState.update { it.copy(currentWeatherRefreshResult = result) }
    private fun updateCurrentWeatherFetchResult(result: CustomResult) =
        _uiState.update { it.copy(currentWeatherFetchResult = result) }

}
enum class WeatherLoadStage(val message: Int) {
    Subscription(R.string.home_subscription_check_failed),
    Allowance(R.string.home_update_limit_check_failed),
    SavedObservation(R.string.home_saved_read_failed),
    LiveObservation(R.string.could_not_fetch_current_weather)
}

data class WeatherLoadIssue(val stage: WeatherLoadStage, val code: String, val message: Int = stage.message)

data class HomeUIState(
    val currentWeather: CurrentWeather? = null,
    val showingSavedWeather: Boolean = false,
    val suggestionsError: Int? = null,
    val weatherIssue: WeatherLoadIssue? = null,
    val suggestions: Suggestions? = null,
    val limit: Limit = Limit(isReached = true),
    val formattedNextUpdateTime: String? = null,
    val currentWeatherRefreshResult: CustomResult = CustomResult.None,
    val currentWeatherFetchResult: CustomResult = CustomResult.None,
    val suggestionsGenerationResult: CustomResult = CustomResult.None
)
