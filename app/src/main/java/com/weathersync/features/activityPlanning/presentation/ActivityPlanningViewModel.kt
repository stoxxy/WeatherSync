package com.weathersync.features.activityPlanning.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.weathersync.R
import com.weathersync.common.ui.TextFieldState
import com.weathersync.common.ui.UIText
import com.weathersync.features.activityPlanning.ForecastDays
import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.features.activityPlanning.domain.ActivityPlanningRepository
import com.weathersync.features.activityPlanning.domain.PlanProgress
import com.weathersync.features.activityPlanning.domain.PlanProgressObserver
import com.weathersync.features.home.data.ObservationArea
import com.weathersync.ui.ActivityPlanningUIEvent
import com.weathersync.utils.AnalyticsManager
import com.weathersync.utils.CustomResult
import com.weathersync.utils.FirebaseEvent
import com.weathersync.utils.ai.localErrorResource
import com.weathersync.utils.subscription.data.SubscriptionInfoDatastore
import com.weathersync.utils.weather.limits.Limit
import com.weathersync.utils.weather.limits.NextUpdateTimeFormatter
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

const val maxActivityInputLength = 400

class ActivityPlanningViewModel(
    private val activityPlanningRepository: ActivityPlanningRepository,
    private val analyticsManager: AnalyticsManager,
    private val nextUpdateTimeFormatter: NextUpdateTimeFormatter,
    subscriptionInfoDatastore: SubscriptionInfoDatastore,
    private val isCurrent: () -> Boolean = { true },
    private val contextKey: () -> String? = { "" },
    modelRevisions: StateFlow<String>? = null,
    private val recentArea: suspend () -> ObservationArea? = { null },
    private val elapsedMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val now: () -> LocalDateTime = LocalDateTime::now,
    private val archive: PlanArchive? = null,
    private val wallTime: () -> Long = System::currentTimeMillis
) : ViewModel() {
    private val _uiState = MutableStateFlow(ActivityPlanningUIState())
    val uiState = _uiState.asStateFlow()
    val showBannerAds = subscriptionInfoDatastore.isSubscribedFlow()
        .map { it?.not() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    private val _uiEvent = MutableSharedFlow<ActivityPlanningUIEvent>()
    val uiEvent = _uiEvent.asSharedFlow()

    // Accessed on Main. The label alone is not unique, e.g. two updates within one second.
    private var snapshot: Pair<String, Forecast>? = null
    private var session = contextKey()
    private var refresh: Job? = null
    private var generation: Job? = null

    private var pendingPlan: PlanTicket? = null
    private var offered: ArchivedPlan? = null

    init {
        if (modelRevisions != null) viewModelScope.launch {
            modelRevisions.collect { reconcileSession() }
        }
        refreshLimits()
    }

    /** Recheck local state when returning from Settings, including changes to units or locale. */
    fun onResume() {
        if (!reconcileSession()) return
        val visible = uiState.value
        if (visible.generationResult != CustomResult.InProgress &&
            (visible.firstStart?.let { it < now() } == true || pendingPlan?.expired(elapsedMillis(), now(), wallTime()) == true)) {
            pendingPlan = null
            _uiState.update { it.withoutAnswer() }
        }
        if (busy()) return
        val days = uiState.value.availableDays
        if (days == null) {
            refreshLimits()
        } else if (snapshot != null) {
            refresh = viewModelScope.launch {
                try {
                    loadSnapshot(days == ForecastDays.PREMIUM.days)
                    val state = uiState.value
                    if ((state.generatedText != null || state.retrySave) && moved()) {
                        pendingPlan = null
                        _uiState.update { it.withoutAnswer() }
                        snackbar(R.string.planner_location_changed)
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    ensureCurrent()
                    updateSnapshot(null)
                    report(e)
                }
            }
        }
    }

    fun handleIntent(intent: ActivityPlanningIntent) {
        if (!reconcileSession()) return
        val state = uiState.value
        when (intent) {
            ActivityPlanningIntent.RestorePlan -> restorePlan()
            ActivityPlanningIntent.RefreshLimits -> refreshLimits()
            ActivityPlanningIntent.GenerateRecommendations -> generateRecommendations()
            ActivityPlanningIntent.CancelGeneration -> if (state.canCancel) edit(state)
            is ActivityPlanningIntent.UseSaved -> {
                if (intent.selected != state.useSaved && (!intent.selected || snapshot != null)) {
                    edit(state.copy(useSaved = intent.selected))
                }
            }
            is ActivityPlanningIntent.Input -> {
                val text = intent.text.take(maxActivityInputLength)
                val error = if (text.isBlank()) UIText.StringResource(R.string.input_cannot_be_empty) else UIText.Empty
                val field = TextFieldState(text, error)
                if (state.activityTextFieldState != field) edit(state.copy(activityTextFieldState = field))
            }
            is ActivityPlanningIntent.SetConstraints ->
                if (state.constraintInput != intent.input) edit(state.copy(constraintInput = intent.input))
            ActivityPlanningIntent.NavigateToPremium -> viewModelScope.launch {
                _uiEvent.emit(ActivityPlanningUIEvent.NavigateToPremium)
            }
        }
    }

    private fun edit(state: ActivityPlanningUIState) {
        // A quota write already sent to Firestore cannot be cancelled by changing the form.
        if (state.generationResult == CustomResult.InProgress && !state.canCancel) return
        generation?.cancel()
        pendingPlan = null
        _uiState.value = state.withoutAnswer()
    }

    private fun reconcileSession(): Boolean {
        val current = if (isCurrent()) contextKey() else null
        if (current == null || current != session) {
            refresh?.cancel()
            generation?.cancel()
            session = current
            snapshot = null
            offered = null
            pendingPlan = null
            val previous = uiState.value
            _uiState.value = if (current == null) ActivityPlanningUIState()
                else ActivityPlanningUIState(activityTextFieldState = previous.activityTextFieldState,
                    constraintInput = previous.constraintInput)
        }
        return current != null
    }

    private suspend fun ensureCurrent() {
        currentCoroutineContext().ensureActive()
        if (!reconcileSession()) throw CancellationException("Planner session ended")
        currentCoroutineContext().ensureActive()
    }

    private fun busy() = refresh?.isActive == true || generation?.isActive == true

    private fun updateSnapshot(current: Pair<String, Forecast>?) {
        val changed = current != snapshot
        snapshot = current
        if (changed) {
            pendingPlan = null
            offered = null
        }
        _uiState.update { previous ->
            val state = if (changed && (previous.generatedText != null || previous.retrySave)) previous.withoutAnswer() else previous
            state.copy(savedLabel = current?.first, savedDays = current?.second?.forecastDays,
                restorablePlanLabel = if (changed) null else state.restorablePlanLabel,
                useSaved = state.useSaved && current != null && !changed)
        }
    }

    private suspend fun loadSnapshot(subscribed: Boolean) {
        val saved = activityPlanningRepository.cachedForecast(subscribed)
        ensureCurrent()
        updateSnapshot(saved)
        val store = archive ?: return
        val context = session ?: return
        if (saved == null || uiState.value.generatedText != null || pendingPlan != null) return
        offered = try {
            val result = store.lookup(context, saved, subscribed, elapsedMillis(), now(), wallTime())
            ensureCurrent()
            result
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ensureCurrent()
            report(e)
            null
        }
        _uiState.update { it.copy(restorablePlanLabel = offered?.plan?.source) }
    }

    /** Only an explicit tap may replace the user's draft with an archived request. */
    private fun restorePlan() {
        val entry = offered ?: return
        if (generation?.isActive == true) return
        refresh?.cancel()
        val state = uiState.value
        val before = if (state.limitsRefreshResult == CustomResult.InProgress)
            state.copy(limitsRefreshResult = CustomResult.None) else state
        _uiState.value = before
        val plan = entry.plan
        refresh = viewModelScope.launch {
            try {
                val problem = sourceProblem(plan.subscribed, plan.useSaved)
                ensureCurrent()
                if (problem != null) {
                    offered = null
                    _uiState.update { it.copy(restorablePlanLabel = null) }
                    snackbar(problem)
                    return@launch
                }
                if (before != uiState.value || entry != offered) return@launch
                if (plan.start < now() || (!entry.confirmed && plan.expired(elapsedMillis(), now(), wallTime()))) {
                    offered = null
                    _uiState.update { it.copy(restorablePlanLabel = null) }
                    snackbar(R.string.planner_retry_expired)
                    return@launch
                }
                offered = null
                pendingPlan = plan.takeUnless { entry.confirmed }
                _uiState.value = before.copy(
                    activityTextFieldState = TextFieldState(plan.activity, UIText.Empty),
                    constraintInput = plan.constraints, useSaved = plan.useSaved, restorablePlanLabel = null,
                    availableDays = before.availableDays ?: before.savedDays,
                    generatedText = plan.text.takeIf { entry.confirmed },
                    firstStart = plan.start.takeIf { entry.confirmed },
                    outputSource = plan.source.takeIf { entry.confirmed },
                    retrySave = !entry.confirmed,
                    generationResult = if (entry.confirmed) CustomResult.Success else CustomResult.Error
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ensureCurrent()
                report(e)
                snackbar(R.string.planner_snapshot_changed)
            }
        }
    }

    private fun refreshLimits() {
        if (busy() || !reconcileSession()) return
        _uiState.update { it.copy(limitsRefreshResult = CustomResult.InProgress) }
        refresh = viewModelScope.launch {
            try {
                // Reading an already authorized regular plan does not require billing or a network.
                if (archive != null && snapshot == null) loadSnapshot(false)
                val subscribed = activityPlanningRepository.isSubscribed()
                ensureCurrent()
                loadSnapshot(subscribed)
                checkLimit(subscribed)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ensureCurrent()
                _uiState.update { it.copy(limitsRefreshResult = CustomResult.Error) }
                report(e)
                snackbar(R.string.could_not_refresh_limits)
            }
        }
    }

    private suspend fun checkLimit(subscribed: Boolean): Boolean {
        val limit = activityPlanningRepository.calculateLimit(isSubscribed = subscribed)
        ensureCurrent()
        val days = if (subscribed) ForecastDays.PREMIUM.days else ForecastDays.REGULAR.days
        _uiState.update {
            it.copy(limit = limit, availableDays = days, limitsRefreshResult = CustomResult.Success,
                formattedNextGenerationTime = limit.nextUpdateDateTime?.let(nextUpdateTimeFormatter::format))
        }
        if (limit.isReached) {
            analytics {
                analyticsManager.logEvent(FirebaseEvent.ACTIVITY_PLANNING_LIMIT, null,
                    "next_generation_time" to (limit.nextUpdateDateTime?.toString() ?: ""))
            }
        }
        return !limit.isReached
    }

    private fun generateRecommendations() {
        if (generation?.isActive == true) return
        val request = uiState.value
        val input = request.activityTextFieldState.value
        if (input.isBlank()) return
        val constraints = request.constraintInput.parse(request.forecastDays ?: ForecastDays.PREMIUM.days) ?: return
        val selected = if (request.useSaved) snapshot ?: return else null
        // Every generation verifies quota itself. A slower pull-to-refresh cannot overwrite it.
        refresh?.cancel()
        val retry = pendingPlan
        _uiState.value = request.withoutAnswer().copy(generationResult = CustomResult.InProgress,
            limitsRefreshResult = if (retry == null) CustomResult.InProgress else CustomResult.Success,
            canCancel = retry == null, retrySave = retry != null)
        val progress = PlanProgressObserver { value ->
            withContext(Dispatchers.Main.immediate) {
                ensureCurrent()
                _uiState.update { it.copy(progress = value) }
            }
        }
        generation = viewModelScope.launch(progress, start = CoroutineStart.LAZY) {
            var subscribed = request.availableDays == ForecastDays.PREMIUM.days
            try {
                ensureCurrent()
                if (retry != null) {
                    confirmPlan(retry)
                    return@launch
                }
                subscribed = activityPlanningRepository.isSubscribed()
                ensureCurrent()
                if (!checkLimit(subscribed)) {
                    restorePreviousAnswer(request, subscribed)
                    _uiState.update { it.copy(generationResult = CustomResult.Error, canCancel = false) }
                    return@launch
                }
                ensureCurrent()
                val forecast = if (selected == null) {
                    activityPlanningRepository.getForecast(isSubscribed = subscribed)
                } else selected.second
                ensureCurrent()
                val current = activityPlanningRepository.cachedForecast(subscribed)
                ensureCurrent()
                updateSnapshot(current)
                if ((archive != null && current == null) || (selected != null && current != selected) ||
                    (current != null && current.second != forecast)) {
                    fail(R.string.planner_snapshot_changed)
                    return@launch
                }
                if (request.constraintInput.parse(forecast.forecastDays) == null) {
                    fail(R.string.planner_no_window)
                    return@launch
                }
                val suggestions = activityPlanningRepository.generateRecommendations(
                    activity = input, isSubscribed = subscribed, forecast = forecast, constraints = constraints)
                ensureCurrent()
                if (suggestions.text.isBlank()) {
                    fail(R.string.local_invalid_request)
                    return@launch
                }
                confirmPlan(PlanTicket(input, request.constraintInput, request.useSaved, suggestions.text,
                    suggestions.firstStart.toString(), current?.first ?: forecast.locality, subscribed,
                    elapsedMillis(), wallTime(), UUID.randomUUID().toString()))
            } catch (e: Exception) {
                if (e is CancellationException) {
                    if (currentCoroutineContext()[Job] == generation && uiState.value.generationResult == CustomResult.InProgress) {
                        _uiState.update { it.withoutAnswer().copy(retrySave = pendingPlan != null) }
                    }
                    throw e
                }
                ensureCurrent()
                report(e)
                val expired = pendingPlan?.expired(elapsedMillis(), now(), wallTime()) == true
                if (expired) pendingPlan = null
                val message = when {
                    expired -> R.string.planner_retry_expired
                    pendingPlan != null -> R.string.planner_save_error
                    uiState.value.limitsRefreshResult == CustomResult.InProgress -> {
                        restorePreviousAnswer(request, subscribed)
                        R.string.planner_quota_unavailable
                    }
                    else -> localErrorResource(e, R.string.could_not_plan_activities)
                }
                fail(message)
            }
        }
        generation?.start()
    }

    private suspend fun moved(useSaved: Boolean = uiState.value.useSaved): Boolean {
        if (useSaved) return false
        val area = snapshot?.second?.area ?: return false
        val latest = try {
            recentArea()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        ensureCurrent()
        return latest != null && area.differsFrom(latest)
    }

    // A denied or offline retry is a failed *new* request. Keep the dated, previously
    // confirmed result only while it still belongs to this input, forecast and session.
    private suspend fun restorePreviousAnswer(previous: ActivityPlanningUIState, subscribed: Boolean) {
        val firstStart = previous.firstStart ?: return
        if (snapshot == null || previous.availableDays != uiState.value.availableDays) return
        try {
            if (sourceProblem(subscribed) != null || firstStart < now()) return
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ensureCurrent()
            report(e)
            return
        }
        _uiState.update { it.copy(generatedText = previous.generatedText, firstStart = firstStart,
            outputSource = previous.outputSource) }
    }

    private suspend fun sourceProblem(subscribed: Boolean, useSaved: Boolean = uiState.value.useSaved): Int? {
        if (snapshot != null) {
            val latest = activityPlanningRepository.cachedForecast(subscribed)
            ensureCurrent()
            if (latest != snapshot) {
                updateSnapshot(latest)
                return R.string.planner_snapshot_changed
            }
        }
        return if (moved(useSaved)) R.string.planner_location_changed else null
    }

    private suspend fun validatePlan(plan: PlanTicket): Boolean {
        val problem = sourceProblem(plan.subscribed)
            ?: if (plan.expired(elapsedMillis(), now(), wallTime())) R.string.planner_retry_expired else return true
        pendingPlan = null
        fail(problem)
        return false
    }

    private suspend fun confirmPlan(plan: PlanTicket) {
        if (!validatePlan(plan)) return
        // Keep the same receipt and model output across an ambiguous write failure.
        pendingPlan = plan
        offered = null
        _uiState.update { it.copy(canCancel = false, progress = null, restorablePlanLabel = null) }
        val source = snapshot
        if (archive != null && source != null) {
            archive.stage(checkNotNull(session), source, plan)
            ensureCurrent()
            if (!validatePlan(plan)) return
        }
        activityPlanningRepository.recordTimestamp(plan.requestId)
        ensureCurrent()
        pendingPlan = null
        if (archive != null && source != null) {
            try {
                archive.confirm(plan.id)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // The original ID remains recoverable even if the local confirmation failed.
                report(e)
            }
            ensureCurrent()
        }
        // A remote write may finish after the source, location or start time changed.
        if (!validatePlan(plan)) return
        _uiState.update { it.copy(generatedText = plan.text, firstStart = plan.start,
            outputSource = plan.source,
            generationResult = CustomResult.Success, retrySave = false) }
        analytics { analyticsManager.logEvent(FirebaseEvent.PLAN_ACTIVITIES, !plan.subscribed) }
    }

    private suspend fun fail(message: Int) {
        _uiState.update { state ->
            state.copy(generationResult = CustomResult.Error, canCancel = false, progress = null, retrySave = pendingPlan != null,
                limitsRefreshResult = if (state.limitsRefreshResult == CustomResult.InProgress)
                    CustomResult.Error else state.limitsRefreshResult)
        }
        snackbar(message)
    }

    private suspend fun snackbar(message: Int) {
        _uiEvent.emit(ActivityPlanningUIEvent.ShowSnackbar(UIText.StringResource(message)))
    }

    private suspend fun analytics(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            report(e)
        }
    }

    private fun report(e: Exception) {
        runCatching { analyticsManager.recordException(IllegalStateException(e.javaClass.simpleName)) }
    }
}

data class ActivityPlanningUIState(
    val savedLabel: String? = null,
    val restorablePlanLabel: String? = null,
    val savedDays: Int? = null,
    val useSaved: Boolean = false,
    val activityTextFieldState: TextFieldState = TextFieldState(),
    val constraintInput: PlanConstraintInput = PlanConstraintInput(),
    val limit: Limit = Limit(isReached = true),
    val formattedNextGenerationTime: String? = null,
    val generatedText: String? = null,
    val firstStart: LocalDateTime? = null,
    val outputSource: String? = null,
    val availableDays: Int? = null,
    val canCancel: Boolean = false,
    val progress: PlanProgress? = null,
    val retrySave: Boolean = false,
    val limitsRefreshResult: CustomResult = CustomResult.None,
    val generationResult: CustomResult = CustomResult.None
) {
    val forecastDays: Int? get() = if (useSaved) savedDays else availableDays

    internal fun withoutAnswer() = copy(generatedText = null, firstStart = null, outputSource = null,
        generationResult = CustomResult.None, canCancel = false, retrySave = false, progress = null,
        limitsRefreshResult = if (generationResult == CustomResult.InProgress &&
            limitsRefreshResult == CustomResult.InProgress) CustomResult.None else limitsRefreshResult)
}
