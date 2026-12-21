package com.weathersync.features.activityPlanning.presentation

import com.weathersync.features.activityPlanning.ForecastRepository
import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.features.activityPlanning.data.ForecastDates
import com.weathersync.features.activityPlanning.data.ForecastUnits
import com.weathersync.features.activityPlanning.data.Hourly
import com.weathersync.features.activityPlanning.data.OpenMeteoForecast
import com.weathersync.features.activityPlanning.domain.PlanAnswer
import com.weathersync.features.activityPlanning.domain.PlanConstraints
import com.weathersync.features.activityPlanning.local.LocalPlannerStore
import com.weathersync.features.activityPlanning.local.SavedForecast
import com.weathersync.utils.ai.ConfirmPlanDuration
import com.weathersync.utils.ai.LocalWeatherAI
import com.weathersync.utils.ai.NoModelSuggestion
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ActivityPlanningViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = mockk<LocalPlannerStore>()
    private val repository = mockk<ForecastRepository>()
    private val ai = mockk<LocalWeatherAI>()
    private var time = Instant.parse("2026-12-14T08:30:00Z")
    private var zone = ZoneId.of("Europe/Warsaw")
    private val payload = OpenMeteoForecast(
        ForecastUnits("iso8601", "°C", "%", "°C", "km/h", "%", "wmo code", "m", "hPa"),
        Hourly(
            listOf("2026-12-14T09:00", "2026-12-14T10:00", "2026-12-14T11:00"),
            List(3) { 12.0 }, List(3) { 75.0 }, List(3) { 9.0 }, List(3) { 8.0 },
            listOf(45.0, 5.0, 10.0), List(3) { 1 }, List(3) { 10000.0 }, List(3) { 1013.0 }
        ), displayZone = zone.id
    )
    private val saved = SavedForecast(payload, "Wrocław", zone.id, time, 2)
    private val answer = PlanAnswer("Plan", LocalDateTime.parse("2026-12-14T10:00"))

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        every { store.hasModel() } returns true
        coEvery { store.readForecast() } returns saved
        coEvery { ai.plan(any(), any(), any(), any(), null) } returns answer
    }

    @After fun reset() = Dispatchers.resetMain()

    private fun planner() = ActivityPlanningViewModel(store, repository, ai, { time }, { zone }, dispatcher)
        .also {
            it.input("  Rower  ")
            dispatcher.scheduler.runCurrent()
        }

    @Test fun offlineGenerationUsesCachedLocalityAndExplicitLimitsOnly() = runTest {
        coEvery { store.readForecast() } returns saved.copy(fetchedAt = time.minusSeconds(6L * 3600))
        val vm = planner()
        val form = PlanConstraintInput("2", "10,5", "−1", "2026-12-14T10:00", "2026-12-14T12:00")
        vm.constraints(form)
        assertTrue(vm.uiState.value.stale)
        assertTrue(vm.uiState.value.canGenerate)
        vm.generate()
        testScheduler.runCurrent()
        assertEquals(answer.text, vm.uiState.value.result)
        val forecast = slot<Forecast>()
        val limits = PlanConstraints(2, 10.5, -1.0, answer.firstStart, answer.firstStart.plusHours(2))
        coVerify(exactly = 1) { ai.plan("Rower", capture(forecast), true, limits, null) }
        assertEquals("Wrocław", forecast.captured.locality)
        assertEquals("2026-12-14T10:00", forecast.captured.forecast.first().time.value)
        assertEquals(5.0, forecast.captured.forecast.first().precipProb.value)
        coVerify(exactly = 0) { repository.getHourlyForecast(any()) }
        vm.constraints(form.copy(wind = "5"))
        assertNull(vm.uiState.value.result)
    }

    @Test fun editableTextAndFormValidationDoNotDiscardUserLimits() = runTest {
        val vm = planner()
        assertEquals(PlanConstraints(), vm.uiState.value.constraints.parse(2))
        assertEquals(PlanConstraints(49), PlanConstraintInput("49").parse(7))
        for (invalid in listOf("0", "49", "-1", "1.5", "2h")) {
            assertNull(PlanConstraintInput(duration = invalid).parse(2))
        }
        for (invalid in listOf("0", "-1", "NaN", "1e2", "+2", "4..5")) {
            assertNull(PlanConstraintInput(wind = invalid).parse(2))
        }
        val text = "a".repeat(maxActivityInputLength) + " before snow"
        vm.input(text)
        assertEquals(text, vm.uiState.value.activity)
        assertFalse(vm.uiState.value.canGenerate)
        vm.generate()
        vm.input("walking")
        vm.constraints(PlanConstraintInput(duration = "2", from = "2026-12-14T11:00", until = "2026-12-14T12:00"))
        assertFalse(vm.uiState.value.canGenerate)
        vm.generate()
        testScheduler.runCurrent()
        coVerify(exactly = 0) { ai.plan(any(), any(), any(), any(), null) }
    }

    @Test fun refreshPersistsTheRequestedHorizonOnlyOnSuccess() = runTest {
        val vm = planner()
        val payloadWithPlace = payload.copy(locality = "Poznań")
        coEvery { repository.getHourlyForecast(ForecastDates.upcoming(7, time)) } returns payloadWithPlace
        coEvery { store.saveForecast(any()) } returns Unit
        vm.refresh(7)
        testScheduler.runCurrent()
        val newSnapshot = SavedForecast(payloadWithPlace, "Poznań", zone.id, time, 7)
        coVerify(exactly = 1) { store.saveForecast(newSnapshot) }
        assertEquals(newSnapshot, vm.uiState.value.forecast)
        coEvery { repository.getHourlyForecast(any()) } throws IOException()
        vm.refresh(2)
        testScheduler.runCurrent()
        assertEquals(PlannerError.REFRESH_FAILED, vm.uiState.value.error)
        assertEquals(newSnapshot, vm.uiState.value.forecast)
        assertTrue(vm.uiState.value.canGenerate)
    }

    @Test fun expiredCacheAndZoneChangesBlockInferenceWithoutNetwork() = runTest {
        val vm = planner()
        zone = ZoneId.of("UTC")
        vm.generate()
        assertTrue(vm.uiState.value.expired)
        zone = ZoneId.of(saved.zone)
        time = time.plusSeconds(24L * 3600)
        vm.generate()
        assertTrue(vm.uiState.value.expired)
        testScheduler.runCurrent()
        coVerify(exactly = 0) { ai.plan(any(), any(), any(), any(), null) }
        coVerify(exactly = 0) { repository.getHourlyForecast(any()) }
    }

    @Test fun repeatedTapsAndEditingDuringGenerationDoNotPublishAnOldAnswer() = runTest {
        val pending = CompletableDeferred<PlanAnswer>()
        coEvery { ai.plan(any(), any(), any(), any(), null) } coAnswers { pending.await() }
        val vm = planner()
        vm.generate()
        vm.generate()
        testScheduler.runCurrent()
        assertTrue(vm.uiState.value.busy)
        coVerify(exactly = 1) { ai.plan(any(), any(), any(), any(), null) }
        vm.input("Nowy cel")
        pending.complete(answer)
        testScheduler.runCurrent()
        assertFalse(vm.uiState.value.busy)
        assertNull(vm.uiState.value.result)
        assertNull(vm.uiState.value.error)
        assertTrue(vm.uiState.value.canGenerate)
    }

    @Test fun modelFailureCanBeRetriedAndPastWindowsAreNeverPublished() = runTest {
        val vm = planner()
        coEvery { ai.plan(any(), any(), any(), any(), null) } throws NoModelSuggestion()
        vm.generate()
        testScheduler.runCurrent()
        assertEquals(PlannerError.NO_SUGGESTION, vm.uiState.value.error)
        assertTrue(vm.uiState.value.canGenerate)
        coEvery { ai.plan(any(), any(), any(), any(), null) } coAnswers {
            time = time.plusSeconds(1801)
            answer
        }
        vm.generate()
        testScheduler.runCurrent()
        assertNull(vm.uiState.value.result)
        assertEquals(PlannerError.NO_WINDOW, vm.uiState.value.error)
    }

    @Test fun durationRequestFromThePlannerIsExposedAsAFormInstruction() = runTest {
        val vm = planner()
        coEvery { ai.plan(any(), any(), any(), any(), null) } throws ConfirmPlanDuration()

        vm.generate()
        testScheduler.runCurrent()

        assertEquals(PlannerError.CONFIRM_DURATION, vm.uiState.value.error)
        assertTrue(vm.uiState.value.canGenerate)
    }
}
