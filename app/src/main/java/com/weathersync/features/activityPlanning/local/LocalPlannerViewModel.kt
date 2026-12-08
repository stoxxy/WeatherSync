package com.weathersync.features.activityPlanning.local

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.weathersync.features.activityPlanning.ForecastRepository
import com.weathersync.features.activityPlanning.data.ForecastDates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

internal data class LocalPlannerUiState(
    val activity: String = "",
    val profile: ActivityProfile = ActivityProfile.GENERAL,
    val droneMaxWindKmh: String = "36",
    val backend: InferenceBackend = InferenceBackend.CPU,
    val hasModel: Boolean = false,
    val forecast: SavedForecast? = null,
    val selected: PlannerHour? = null,
    val metrics: InferenceMetrics? = null,
    val busy: Boolean = false,
    val message: String? = null,
    val messageIsError: Boolean = false,
    val warning: String? = null
) {
    val validSafetyLimit: Boolean
        get() = profile != ActivityProfile.DRONE ||
            droneMaxWindKmh.toDoubleOrNull()?.let { it.isFinite() && it in 1.0..100.0 } == true
}

internal class LocalPlannerViewModel(
    private val store: LocalPlannerStore,
    private val forecastRepository: ForecastRepository
) : ViewModel() {
    private val _uiState = MutableStateFlow(LocalPlannerUiState())
    val uiState = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val cached = store.readForecast()
            val hasModel = store.hasModel()
            _uiState.update {
                it.copy(
                    hasModel = it.hasModel || hasModel,
                    forecast = it.forecast ?: cached
                )
            }
        }
    }

    fun input(value: String) = _uiState.update {
        it.copy(
            activity = value.take(MAX_ACTIVITY_LENGTH),
            selected = null,
            metrics = null,
            message = null,
            warning = null
        )
    }

    fun profile(value: ActivityProfile) = _uiState.update {
        it.copy(profile = value, selected = null, metrics = null, message = null, warning = null)
    }

    fun backend(value: InferenceBackend) = _uiState.update {
        it.copy(backend = value, selected = null, metrics = null, message = null, warning = null)
    }

    fun droneMaxWindKmh(value: String) {
        if (value.length <= 5 && value.all { it.isDigit() || it == '.' }) {
            _uiState.update {
                it.copy(
                    droneMaxWindKmh = value,
                    selected = null,
                    metrics = null,
                    message = null,
                    warning = null
                )
            }
        }
    }

    fun importModel(uri: Uri) = runOperation(Operation.MODEL_IMPORT) {
        store.importModel(uri)
        _uiState.update {
            it.copy(
                hasModel = store.hasModel(),
                message = "Local model imported",
                messageIsError = false
            )
        }
    }

    fun refresh(days: Int) = runOperation(Operation.FORECAST_REFRESH) {
        val saved = fetchAndSaveForecast(days)
        _uiState.update {
            it.copy(
                forecast = saved,
                selected = null,
                metrics = null,
                message = "Forecast saved on this device",
                messageIsError = false,
                warning = null
            )
        }
    }

    fun generate() = runOperation(Operation.INFERENCE) {
        val state = _uiState.value
        require(state.activity.isNotBlank()) { "Describe an activity first" }
        require(state.validSafetyLimit) { "Enter a wind limit between 1 and 100 km/h" }
        require(state.hasModel) { "Import a .litertlm model first" }
        val forecast = requireNotNull(state.forecast) { "Refresh the forecast first" }
        require(forecast.isUsable()) {
            "The saved forecast is older than 24 hours. Refresh it before generating"
        }
        val warning = if (forecast.isFresh()) {
            null
        } else {
            "Using a saved forecast older than six hours. Refresh it for current conditions"
        }
        val windLimit = state.droneMaxWindKmh.toDoubleOrNull() ?: 36.0
        val recommendation = store.recommend(
            activity = state.activity,
            forecast = forecast,
            profile = state.profile,
            droneMaxWindKmh = windLimit,
            backend = state.backend
        )
        _uiState.update {
            it.copy(
                selected = recommendation.hour,
                metrics = recommendation.metrics,
                message = if (recommendation.hour == null) "No safe matching hour was found" else null,
                messageIsError = false,
                warning = warning
            )
        }
    }

    private suspend fun fetchAndSaveForecast(days: Int): SavedForecast {
        require(days == 2 || days == 7) { "Only two- and seven-day forecasts are supported" }
        val zone = ZoneId.systemDefault()
        val now = LocalDateTime.now(zone)
        val start = now.truncatedTo(ChronoUnit.HOURS)
        val format = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")
        val forecast = forecastRepository.getHourlyForecast(
            ForecastDates(
                startDate = start.format(format),
                endDate = start.plusDays(days.toLong()).format(format),
                days = days
            )
        )
        require(PlannerInput.from(forecast, now).hours.isNotEmpty()) {
            "The weather service returned no usable future hours"
        }
        return SavedForecast(
            data = forecast,
            locality = forecast.locality,
            zone = zone.id,
            fetchedAt = Instant.now(),
            days = days
        ).also { store.saveForecast(it) }
    }

    private fun runOperation(operation: Operation, block: suspend () -> Unit) {
        if (_uiState.value.busy) return
        _uiState.update {
            it.copy(
                busy = true,
                selected = null,
                metrics = null,
                message = null,
                warning = null
            )
        }
        viewModelScope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: InsufficientMemoryException) {
                _uiState.update {
                    it.copy(
                        message = "Not enough free memory to load this model safely. " +
                            "Available: ${error.availableMb} MB; required: about ${error.requiredMb} MB. " +
                            "Close other apps and try again",
                        messageIsError = true
                    )
                }
            } catch (error: LinkageError) {
                val detail = generateSequence(error as Throwable?) { it.cause }
                    .lastOrNull()
                    ?.let { cause ->
                        listOfNotNull(cause::class.simpleName, cause.message?.take(160))
                            .joinToString(": ")
                    }
                    .orEmpty()
                val explanation = when (operation) {
                    Operation.MODEL_IMPORT -> "The selected model format is not supported"
                    Operation.FORECAST_REFRESH -> "Weather refresh failed because a required runtime component is unavailable"
                    Operation.INFERENCE -> "This model or inference backend is not supported on the device"
                }
                _uiState.update {
                    it.copy(
                        message = if (detail.isBlank()) explanation else "$explanation ($detail)",
                        messageIsError = true
                    )
                }
            } catch (_: OutOfMemoryError) {
                _uiState.update {
                    it.copy(message = "The model exhausted available device memory", messageIsError = true)
                }
            } catch (_: SecurityException) {
                _uiState.update {
                    it.copy(message = "Location permission is required to refresh weather", messageIsError = true)
                }
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(message = error.message ?: "The operation failed", messageIsError = true)
                }
            } finally {
                _uiState.update { it.copy(busy = false) }
            }
        }
    }

    private enum class Operation {
        MODEL_IMPORT,
        FORECAST_REFRESH,
        INFERENCE
    }
}
