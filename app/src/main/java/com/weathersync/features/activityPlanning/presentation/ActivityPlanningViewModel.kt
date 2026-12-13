package com.weathersync.features.activityPlanning.presentation

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.weathersync.features.activityPlanning.ForecastRepository
import com.weathersync.features.activityPlanning.data.ForecastDates
import com.weathersync.features.activityPlanning.data.toForecast
import com.weathersync.features.activityPlanning.domain.PlanProgress
import com.weathersync.features.activityPlanning.domain.PlanProgressObserver
import com.weathersync.features.activityPlanning.local.InsufficientMemoryException
import com.weathersync.features.activityPlanning.local.LocalPlannerStore
import com.weathersync.features.activityPlanning.local.MissingLocalModel
import com.weathersync.features.activityPlanning.local.SavedForecast
import com.weathersync.utils.ai.ConfirmPlanDuration
import com.weathersync.utils.ai.ForecastTooDetailed
import com.weathersync.utils.ai.InvalidPlannerActivity
import com.weathersync.utils.ai.LocalWeatherAI
import com.weathersync.utils.ai.NoForecastWindow
import com.weathersync.utils.ai.NoModelSuggestion
import com.weathersync.utils.weather.LocationProblem
import com.weathersync.utils.weather.WeatherLocationException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val maxActivityInputLength = 400

internal enum class PlannerOperation { IMPORT, REFRESH, GENERATE }
internal enum class PlannerError {
    IMPORT_FAILED, REFRESH_FAILED, LOCATION_DENIED, LOCATION_DISABLED, NO_FIX, MODEL_MISSING,
    MEMORY, RUNTIME, FORECAST_EXPIRED, INVALID_ACTIVITY, CONFIRM_DURATION, NO_WINDOW,
    TOO_DETAILED, NO_SUGGESTION, GENERATION_FAILED
}

internal data class ActivityPlanningUIState(
    val activity: String = "",
    val constraints: PlanConstraintInput = PlanConstraintInput(),
    val hasModel: Boolean = false,
    val forecast: SavedForecast? = null,
    val stale: Boolean = false,
    val expired: Boolean = false,
    val result: String? = null,
    val firstStart: LocalDateTime? = null,
    val operation: PlannerOperation? = null,
    val progress: PlanProgress? = null,
    val error: PlannerError? = null
) {
    val busy get() = operation != null
    val canGenerate get() = !busy && hasModel && forecast != null && !expired &&
        activity.isNotBlank() && activity.length <= maxActivityInputLength &&
        constraints.parse(forecast.days) != null

    fun withoutResult() = copy(result = null, firstStart = null, error = null)
}

internal class ActivityPlanningViewModel(
    private val store: LocalPlannerStore,
    private val repository: ForecastRepository,
    private val ai: LocalWeatherAI,
    private val now: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val background: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {
    private val state = MutableStateFlow(ActivityPlanningUIState())
    val uiState = state.asStateFlow()
    private var generation: Job? = null

    init {
        viewModelScope.launch {
            val model = withContext(background) { store.hasModel() }
            state.update { it.copy(hasModel = it.hasModel || model) }
            val saved = store.readForecast()?.takeIf {
                it.days in setOf(2, 7) && it.data.displayZone == it.zone &&
                    runCatching { it.data.toForecast(it.days).forecast.isNotEmpty() }.getOrDefault(false)
            }
            // An explicit refresh may already have returned during the disk read.
            state.update { it.copy(forecast = it.forecast ?: saved).checked() }
        }
        viewModelScope.launch {
            state.subscriptionCount.collectLatest { observers ->
                while (observers > 0) {
                    state.update { it.checked() }
                    delay(30_000)
                }
            }
        }
    }

    private fun ActivityPlanningUIState.checked(): ActivityPlanningUIState {
        val saved = forecast ?: return this
        val time = now()
        val currentZone = zone()
        val invalid = saved.zone != currentZone.id || !saved.isUsable(time)
        val past = firstStart?.let { it < LocalDateTime.ofInstant(time, currentZone) } == true
        val clear = invalid || past
        return copy(
            stale = !invalid && !saved.isFresh(time),
            expired = invalid,
            result = if (clear) null else result,
            firstStart = if (clear) null else firstStart
        )
    }

    // Keep an overlong paste editable. Truncating the request could drop a qualification.
    fun input(value: String) {
        if (value == uiState.value.activity) return
        cancel()
        state.update { it.withoutResult().copy(activity = value) }
    }

    fun constraints(value: PlanConstraintInput) {
        if (value == uiState.value.constraints) return
        cancel()
        state.update { it.withoutResult().copy(constraints = value) }
    }

    fun importModel(uri: Uri) = runOperation(PlannerOperation.IMPORT) {
        store.importModel(uri)
        state.update { it.copy(hasModel = true) }
    }

    fun refresh(days: Int) = runOperation(PlannerOperation.REFRESH) {
        require(days == 2 || days == 7)
        val requestedAt = now()
        val forecast = repository.getHourlyForecast(ForecastDates.upcoming(days, requestedAt))
        val snapshot = SavedForecast(forecast, forecast.locality, zone().id, requestedAt, days)
        store.saveForecast(snapshot)
        state.update { it.copy(forecast = snapshot).checked() }
    }

    fun generate() {
        state.update { it.checked() }
        val request = uiState.value
        if (!request.canGenerate) return
        val saved = request.forecast ?: return
        val limits = request.constraints.parse(saved.days) ?: return
        runOperation(PlannerOperation.GENERATE) {
            // The locality on the API payload is transient, the snapshot retains its display name.
            val forecast = saved.data.copy(locality = saved.locality).toForecast(saved.days)
            val progress = PlanProgressObserver { value ->
                currentCoroutineContext().ensureActive()
                state.update { it.copy(progress = value) }
            }
            val answer = withContext(progress + background) {
                ai.plan(request.activity.trim(), forecast, use24h = true, constraints = limits)
            }
            currentCoroutineContext().ensureActive()
            state.update {
                val ready = it.copy(result = answer.text, firstStart = answer.firstStart).checked()
                when {
                    ready.expired -> ready.copy(error = PlannerError.FORECAST_EXPIRED)
                    ready.result == null -> ready.copy(error = PlannerError.NO_WINDOW)
                    else -> ready
                }
            }
        }
    }

    fun cancel() {
        generation?.cancel()
    }

    private fun runOperation(operation: PlannerOperation, body: suspend () -> Unit) {
        if (uiState.value.busy) return
        state.update { it.withoutResult().copy(operation = operation) }
        val job = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                body()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                state.update {
                    it.copy(
                        error = operation.errorFor(e),
                        hasModel = it.hasModel && e !is MissingLocalModel
                    )
                }
            } catch (_: OutOfMemoryError) {
                state.update { it.copy(error = PlannerError.MEMORY) }
            } catch (_: LinkageError) {
                state.update { it.copy(error = PlannerError.RUNTIME) }
            } finally {
                state.update { it.copy(operation = null, progress = null).checked() }
            }
        }
        if (operation == PlannerOperation.GENERATE) generation = job
    }

    private fun PlannerOperation.errorFor(error: Exception): PlannerError = when (error) {
        is InsufficientMemoryException -> PlannerError.MEMORY
        is MissingLocalModel -> PlannerError.MODEL_MISSING
        is InvalidPlannerActivity -> PlannerError.INVALID_ACTIVITY
        is ConfirmPlanDuration -> PlannerError.CONFIRM_DURATION
        is NoForecastWindow -> PlannerError.NO_WINDOW
        is ForecastTooDetailed -> PlannerError.TOO_DETAILED
        is NoModelSuggestion -> PlannerError.NO_SUGGESTION
        is WeatherLocationException -> when (error.problem) {
            LocationProblem.PERMISSION -> PlannerError.LOCATION_DENIED
            LocationProblem.DISABLED -> PlannerError.LOCATION_DISABLED
            LocationProblem.NO_FIX -> PlannerError.NO_FIX
        }
        else -> when {
            error.cause is OutOfMemoryError -> PlannerError.MEMORY
            error.cause is LinkageError -> PlannerError.RUNTIME
            this == PlannerOperation.IMPORT -> PlannerError.IMPORT_FAILED
            this == PlannerOperation.REFRESH && error is SecurityException -> PlannerError.LOCATION_DENIED
            this == PlannerOperation.REFRESH -> PlannerError.REFRESH_FAILED
            else -> PlannerError.GENERATION_FAILED
        }
    }
}
