package com.weathersync.features.home.viewModel

import androidx.lifecycle.viewModelScope
import com.weathersync.R
import com.weathersync.common.MainDispatcherRule
import com.weathersync.common.TestClock
import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.ObservationArea
import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.data.db.CachedHome
import com.weathersync.features.home.domain.HomeAdviceResult
import com.weathersync.features.home.domain.HomeRepository
import com.weathersync.features.home.domain.WeatherUpdater
import com.weathersync.features.home.presentation.HomeIntent
import com.weathersync.features.home.presentation.HomeViewModel
import com.weathersync.utils.AnalyticsManager
import com.weathersync.utils.CustomResult
import com.weathersync.utils.subscription.data.SubscriptionInfoDatastore
import com.weathersync.utils.weather.limits.Limit
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HomeSessionTest {
    @get:Rule val main = MainDispatcherRule()
    private val saved = CurrentWeather(
        locality = "Wrocław", time = "2026-12-10T12:00", weatherCode = 3,
        temp = 4.0, tempUnit = "°C", windSpeed = 8.0, windSpeedUnit = "km/h",
        area = ObservationArea.from(51.11, 17.04)
    )
    private val tips = Suggestions(
        recommendedActivities = listOf("A", "B"),
        unrecommendedActivities = listOf("C", "D"),
        whatToBring = listOf("E", "F")
    )
    private val repository = mockk<HomeRepository>(relaxed = true) {
        coEvery { cachedSnapshot() } returns CachedHome(saved, tips)
        coEvery { isSubscribed() } returns false
        coEvery { calculateLimit(any(), any()) } returns Limit(false)
        coEvery { getCurrentWeather(false) } returns saved
        coEvery { generateSuggestions(any(), any(), any(), any()) } returns HomeAdviceResult(tips, true)
    }
    private var area: ObservationArea? = null
    private var current = true
    private val instances = mutableListOf<HomeViewModel>()

    @After fun close() {
        instances.forEach { it.viewModelScope.cancel() }
    }

    private fun viewModel(clock: Clock = Clock.fixed(Instant.parse("2026-12-10T12:30:00Z"), ZoneOffset.UTC)) = HomeViewModel(
        repository, mockk<AnalyticsManager>(relaxed = true), mockk(relaxed = true),
        mockk<SubscriptionInfoDatastore> { every { isSubscribedFlow() } returns flowOf(false) },
        WeatherUpdater(clock, 120),
        isCurrent = { current },
        recentArea = { area }
    ).also { instances += it }

    @Test fun revokedPermissionReadsSavedWeatherWithoutNetworkOrGeneration() = runTest {
        val vm = viewModel()
        vm.handleIntent(HomeIntent.ReadSavedWeather)
        testScheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.showingSavedWeather)
        assertEquals(saved, vm.uiState.value.currentWeather)
        assertEquals(tips, vm.uiState.value.suggestions)
        assertEquals(R.string.weather_location_permission, vm.uiState.value.weatherIssue?.message)
        assertEquals(CustomResult.Success, vm.uiState.value.currentWeatherFetchResult)
        coVerify(exactly = 0) { repository.isSubscribed() }
        coVerify(exactly = 0) { repository.generateSuggestions(any(), any(), any(), any()) }
    }

    @Test fun revokedPermissionKeepsOnlyDatedWeatherFromAnExpiredSnapshot() = runTest {
        for (time in listOf("2026-12-10T10:30", "2026-12-10T12:31", "invalid", null)) {
            val observation = saved.copy(time = time)
            coEvery { repository.cachedSnapshot() } returns CachedHome(observation, tips)
            val vm = viewModel()
            vm.handleIntent(HomeIntent.ReadSavedWeather)
            testScheduler.advanceUntilIdle()
            assertTrue(vm.uiState.value.showingSavedWeather)
            assertEquals(observation, vm.uiState.value.currentWeather)
            assertNull(vm.uiState.value.suggestions)
        }
        coVerify(exactly = 0) { repository.isSubscribed() }
        coVerify(exactly = 0) { repository.generateSuggestions(any(), any(), any(), any()) }
    }

    @Test fun serverCooldownDoesNotExtendTheLifetimeOfAnObservation() = runTest {
        val expired = saved.copy(time = "2026-12-10T10:30")
        coEvery { repository.cachedSnapshot() } returns CachedHome(expired, tips)
        coEvery { repository.calculateLimit(false, false) } returns Limit(true)
        coEvery { repository.getCurrentWeather(true) } returns expired
        val vm = viewModel()
        vm.handleIntent(HomeIntent.GetCurrentWeather)
        testScheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.showingSavedWeather)
        assertEquals(expired, vm.uiState.value.currentWeather)
        assertNull(vm.uiState.value.suggestions)
        assertEquals(R.string.home_observation_expired, vm.uiState.value.weatherIssue?.message)
        coVerify(exactly = 0) { repository.generateSuggestions(any(), any(), any(), any()) }
        coVerify(exactly = 0) { repository.recordTimestamp() }
    }

    @Test fun cachedObservationCanExpireDuringInference() = runTest {
        val clock = TestClock().apply { setInstant(Instant.parse("2026-12-10T13:59:59Z")) }
        val observation = saved.copy(time = "2026-12-10T12:00Z")
        val answer = CompletableDeferred<HomeAdviceResult>()
        coEvery { repository.cachedSnapshot() } returns CachedHome(observation, null)
        coEvery { repository.getCurrentWeather(true) } returns observation
        coEvery { repository.generateSuggestions(any(), any(), any(), any()) } coAnswers { answer.await() }
        val vm = viewModel(clock)
        vm.handleIntent(HomeIntent.GetCurrentWeather)
        testScheduler.runCurrent()
        assertEquals(CustomResult.InProgress, vm.uiState.value.suggestionsGenerationResult)
        clock.advanceBy(1_000L)
        answer.complete(HomeAdviceResult(tips, true))
        testScheduler.advanceUntilIdle()
        assertEquals(observation, vm.uiState.value.currentWeather)
        assertNull(vm.uiState.value.suggestions)
        assertEquals(R.string.home_observation_expired, vm.uiState.value.weatherIssue?.message)
        coVerify(exactly = 0) { repository.insertWeatherAndSuggestions(any(), any()) }
        coVerify(exactly = 0) { repository.recordTimestamp() }
    }

    @Test fun moveDuringGenerationCannotPublishOrPersistAdviceForThePreviousArea() = runTest {
        val answer = CompletableDeferred<HomeAdviceResult>()
        coEvery { repository.generateSuggestions(any(), any(), any(), any()) } coAnswers { answer.await() }
        val vm = viewModel()
        area = saved.area
        vm.handleIntent(HomeIntent.RefreshCurrentWeather)
        testScheduler.runCurrent()
        assertEquals(CustomResult.InProgress, vm.uiState.value.suggestionsGenerationResult)
        area = ObservationArea.from(52.23, 21.01)
        answer.complete(HomeAdviceResult(tips, true))
        testScheduler.advanceUntilIdle()
        assertNull(vm.uiState.value.suggestions)
        assertNull(vm.uiState.value.currentWeather)
        assertEquals(R.string.home_location_changed, vm.uiState.value.weatherIssue?.message)
        assertEquals(CustomResult.Error, vm.uiState.value.currentWeatherFetchResult)
        coVerify(exactly = 0) { repository.insertWeatherAndSuggestions(any(), any()) }
        coVerify(exactly = 0) { repository.recordTimestamp() }
    }

    @Test fun missingFixKeepsLabeledCacheAndKnownMoveDetachesAdviceAcrossReentry() = runTest {
        val vm = viewModel()
        vm.handleIntent(HomeIntent.GetCurrentWeather)
        testScheduler.advanceUntilIdle()
        assertEquals(tips, vm.uiState.value.suggestions)
        assertTrue(vm.uiState.value.showingSavedWeather)
        area = ObservationArea.from(52.23, 21.01)
        for (instance in listOf(vm, viewModel())) {
            instance.handleIntent(HomeIntent.GetCurrentWeather)
            testScheduler.advanceUntilIdle()
            assertNull(instance.uiState.value.suggestions)
            assertNull(instance.uiState.value.currentWeather)
            assertEquals(R.string.home_location_changed, instance.uiState.value.weatherIssue?.message)
        }
        coVerify(exactly = 0) { repository.calculateLimit(any(), any()) }
        coVerify(exactly = 0) { repository.recordTimestamp() }
        val newPlace = saved.copy(locality = "Warsaw", area = area)
        coEvery { repository.getCurrentWeather(false) } returns newPlace
        vm.handleIntent(HomeIntent.RefreshCurrentWeather)
        testScheduler.advanceUntilIdle()
        assertEquals(newPlace, vm.uiState.value.currentWeather)
        assertNull(vm.uiState.value.weatherIssue)
        coVerify(exactly = 1) { repository.generateSuggestions(false, false, newPlace, true) }
    }

    @Test fun adjacentCellsAndAntimeridianDoNotTriggerFalseMove() {
        assertFalse(ObservationArea.from(51.14, 17.04).differsFrom(ObservationArea.from(51.16, 17.06)))
        assertFalse(ObservationArea.from(0.0, 179.99).differsFrom(ObservationArea.from(0.0, -179.99)))
        assertTrue(ObservationArea.from(51.11, 17.04).differsFrom(ObservationArea.from(52.23, 21.01)))
    }

    @Test fun lateAdviceForAnotherSessionCannotReachUiOrCache() = runTest {
        val answer = CompletableDeferred<HomeAdviceResult>()
        coEvery { repository.generateSuggestions(any(), any(), any(), any()) } coAnswers { answer.await() }
        val vm = viewModel()
        vm.handleIntent(HomeIntent.RefreshCurrentWeather)
        testScheduler.runCurrent()
        assertEquals(CustomResult.InProgress, vm.uiState.value.suggestionsGenerationResult)
        current = false
        answer.complete(HomeAdviceResult(tips, true))
        testScheduler.advanceUntilIdle()
        assertNull(vm.uiState.value.suggestions)
        assertNull(vm.uiState.value.currentWeather)
        coVerify(exactly = 0) { repository.insertWeatherAndSuggestions(any(), any()) }
        coVerify(exactly = 0) { repository.recordTimestamp() }
    }

    @Test fun delayedTimestampDoesNotBlockAnotherDeliberateGesture() = runTest {
        val timestamp = CompletableDeferred<Unit>()
        coEvery { repository.recordTimestamp() } coAnswers { timestamp.await() }
        val vm = viewModel()
        repeat(2) {
            vm.handleIntent(HomeIntent.RefreshCurrentWeather)
            testScheduler.runCurrent()
            assertEquals(CustomResult.Success, vm.uiState.value.currentWeatherRefreshResult)
            assertEquals(tips, vm.uiState.value.suggestions)
        }
        coVerify(exactly = 2) { repository.generateSuggestions(false, false, saved, true) }
        timestamp.complete(Unit)
        testScheduler.advanceUntilIdle()
    }
}
