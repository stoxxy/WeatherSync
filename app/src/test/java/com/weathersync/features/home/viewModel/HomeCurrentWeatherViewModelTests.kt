package com.weathersync.features.home.viewModel

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.weathersync.common.MainDispatcherRule
import com.weathersync.common.utils.createDescendingTimestamps
import com.weathersync.common.weather.fetchedWeatherUnits
import com.weathersync.features.home.HomeBaseRule
import com.weathersync.features.home.getMockedWeather
import com.weathersync.features.home.presentation.HomeIntent
import com.weathersync.features.home.presentation.WeatherLoadStage
import com.weathersync.features.home.toCurrentWeather
import com.weathersync.utils.CustomResult
import com.weathersync.utils.FirebaseEvent
import io.ktor.client.plugins.ClientRequestException
import io.ktor.http.HttpStatusCode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyAll
import java.time.LocalDateTime
import java.util.Locale
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeCurrentWeatherViewModelTests {
    @get: Rule(order = 1)
    val homeBaseRule = HomeBaseRule()
    @get: Rule(order = 0)
    val dispatcherRule = MainDispatcherRule(homeBaseRule.testDispatcher)

    @Test
    fun getCurrentWeather_limitNotReached_success() = runTest {
        homeBaseRule.viewModel.handleIntent(HomeIntent.GetCurrentWeather)
        homeBaseRule.advance(this)
        homeBaseRule.crashlyticsExceptionSlot.apply {
            if (isCaptured) println(captured)
            assertFalse(isCaptured)
        }
        assertEquals(CustomResult.Success, homeBaseRule.viewModel.uiState.value.currentWeatherFetchResult)
        assertEquals(getMockedWeather(fetchedWeatherUnits).toCurrentWeather(), homeBaseRule.viewModel.uiState.value.currentWeather)
        coVerify { homeBaseRule.weatherUnitsManager.getUnits() }
        homeBaseRule.homeRepository.apply {
            coVerify { isSubscribed() }
            coVerify { calculateLimit(isSubscribed = false, refresh = false) }
            coVerify { getCurrentWeather(isLimitReached = false) }
            coVerify { generateSuggestions(isLimitReached = false,
                isSubscribed = false,
                currentWeather = getMockedWeather(fetchedWeatherUnits).toCurrentWeather()) }
            coVerify { recordTimestamp() }
            coVerify { insertWeatherAndSuggestions(
                currentWeather = getMockedWeather(fetchedWeatherUnits).toCurrentWeather(),
                suggestions = homeBaseRule.testSuggestions
            ) }
        }
        homeBaseRule.testHelper.apply {
            verifyAnalyticsEvent(FirebaseEvent.CURRENT_WEATHER_FETCH_LIMIT, true)
            verifyAnalyticsEvent(FirebaseEvent.FETCH_CURRENT_WEATHER, false)
            verifyAnalyticsEvent(FirebaseEvent.GENERATE_SUGGESTIONS, false)
        }
    }
    @Test
    fun getCurrentWeather_limitReached_localWeatherIsNull() = runTest {
        val timestamps = createDescendingTimestamps(
            limitManagerConfig = homeBaseRule.regularLimitManagerConfig,
            currTimeMillis = homeBaseRule.testClock.millis())
        homeBaseRule.apply {
            setupLimitManager(timestamps = timestamps)
            setupHomeRepository(isSubscribed = false)
            setupViewModel()
            viewModel.handleIntent(HomeIntent.GetCurrentWeather)
            advance(this@runTest)
        }
        assertEquals(CustomResult.Success, homeBaseRule.viewModel.uiState.value.currentWeatherFetchResult)
        val localWeather = homeBaseRule.currentWeatherLocalDB.currentWeatherDao().getWeather()
        assertTrue(listOf(
            homeBaseRule.viewModel.uiState.value.currentWeather,
            localWeather, homeBaseRule.viewModel.uiState.value.suggestions).all { it == null })
        homeBaseRule.homeRepository.apply {
            coVerify { isSubscribed() }
            coVerify { calculateLimit(isSubscribed = false, refresh = false) }
            coVerify { getCurrentWeather(isLimitReached = true) }
            coVerify(inverse = true) { recordTimestamp() }
            coVerify(inverse = true) { generateSuggestions(isLimitReached = true,
                isSubscribed = false,
                currentWeather = getMockedWeather(fetchedWeatherUnits).toCurrentWeather()) }
        }
        homeBaseRule.testHelper.apply {
            verifyAnalyticsEvent(FirebaseEvent.CURRENT_WEATHER_FETCH_LIMIT, false,
                "next_update_time" to homeBaseRule.viewModel.uiState.value.limit.nextUpdateDateTime!!.toString())
            verifyAnalyticsEvent(FirebaseEvent.FETCH_CURRENT_WEATHER, false)
            verifyAnalyticsEvent(FirebaseEvent.GENERATE_SUGGESTIONS, true)
        }
    }

    @Test
    fun repeatedEntryWithinTwoHoursUsesCompleteSnapshotWithoutNetworkOrInference() = runTest {
        val weather = getMockedWeather(fetchedWeatherUnits).toCurrentWeather().copy(
            time = LocalDateTime.now(homeBaseRule.testClock).minusMinutes(119).toString())
        homeBaseRule.currentWeatherLocalDB.currentWeatherDao().saveSnapshot(weather, homeBaseRule.testSuggestions)
        repeat(2) {
            homeBaseRule.viewModel.handleIntent(HomeIntent.GetCurrentWeather)
            homeBaseRule.advance(this)
        }

        val state = homeBaseRule.viewModel.uiState.value
        assertEquals(CustomResult.Success, state.currentWeatherFetchResult)
        assertEquals(weather, state.currentWeather)
        assertEquals(homeBaseRule.testSuggestions, state.suggestions)
        assertTrue(state.showingSavedWeather)
        coVerify(exactly = 0) { homeBaseRule.weatherUnitsManager.getUnits() }
        homeBaseRule.homeRepository.apply {
            coVerify(exactly = 0) { isSubscribed() }
            coVerify(exactly = 0) { calculateLimit(any(), any()) }
            coVerify(exactly = 0) { getCurrentWeather(any()) }
            coVerify(exactly = 0) { generateSuggestions(any(), any(), any(), any()) }
            coVerify(exactly = 0) { recordTimestamp() }
            coVerify(exactly = 0) { insertWeatherAndSuggestions(any(), any()) }
        }
    }

    @Test
    fun freshObservationWithoutAdviceUsesItForAllowedGeneration() = runTest {
        val weather = getMockedWeather(fetchedWeatherUnits).toCurrentWeather().copy(
            time = LocalDateTime.now(homeBaseRule.testClock).minusMinutes(5).toString())
        homeBaseRule.currentWeatherLocalDB.currentWeatherDao().insertWeather(weather)
        homeBaseRule.viewModel.handleIntent(HomeIntent.GetCurrentWeather)
        homeBaseRule.advance(this)
        val state = homeBaseRule.viewModel.uiState.value
        assertEquals(homeBaseRule.testSuggestions, state.suggestions)
        assertTrue(state.showingSavedWeather)
        homeBaseRule.homeRepository.apply {
            coVerify(exactly = 1) { calculateLimit(false, false) }
            coVerify(exactly = 0) { getCurrentWeather(false) }
            coVerify(exactly = 1) { generateSuggestions(false, false, weather) }
        }
    }

    @Test
    fun billingFailureOnReentryCannotRestoreExpiredAdvice() = runTest {
        val weather = getMockedWeather(fetchedWeatherUnits).toCurrentWeather().copy(
            time = LocalDateTime.now(homeBaseRule.testClock).minusMinutes(119).toString())
        homeBaseRule.currentWeatherLocalDB.currentWeatherDao().saveSnapshot(weather, homeBaseRule.testSuggestions)
        val vm = homeBaseRule.viewModel
        vm.handleIntent(HomeIntent.GetCurrentWeather)
        homeBaseRule.advance(this)
        assertEquals(homeBaseRule.testSuggestions, vm.uiState.value.suggestions)
        homeBaseRule.testClock.advanceBy(60_000L)
        coEvery { homeBaseRule.homeRepository.isSubscribed() } throws homeBaseRule.exception
        vm.handleIntent(HomeIntent.GetCurrentWeather)
        homeBaseRule.advance(this)
        assertEquals(WeatherLoadStage.Subscription, vm.uiState.value.weatherIssue?.stage)
        assertTrue(vm.uiState.value.showingSavedWeather)
        assertEquals(weather, vm.uiState.value.currentWeather)
        assertEquals(null, vm.uiState.value.suggestions)
        coVerify(exactly = 0) { homeBaseRule.homeRepository.generateSuggestions(any(), any(), any(), any()) }
    }

    @Test
    fun startupAllowanceFailureKeepsObservationAndManualRetryRecovers() = runTest {
        val weather = getMockedWeather(fetchedWeatherUnits).toCurrentWeather().copy(
            time = LocalDateTime.now(homeBaseRule.testClock).minusMinutes(5).toString())
        homeBaseRule.currentWeatherLocalDB.currentWeatherDao().insertWeather(weather)
        coEvery { homeBaseRule.homeRepository.calculateLimit(false, false) } throws homeBaseRule.exception
        homeBaseRule.viewModel.handleIntent(HomeIntent.GetCurrentWeather)
        homeBaseRule.advance(this)
        val failed = homeBaseRule.viewModel.uiState.value
        assertTrue(failed.showingSavedWeather)
        assertEquals(weather, failed.currentWeather)
        assertEquals(WeatherLoadStage.Allowance, failed.weatherIssue?.stage)
        assertEquals(CustomResult.Error, failed.currentWeatherFetchResult)
        coVerify(exactly = 0) { homeBaseRule.homeRepository.generateSuggestions(any(), any(), any()) }

        homeBaseRule.viewModel.handleIntent(HomeIntent.RefreshCurrentWeather)
        homeBaseRule.advance(this)
        val recovered = homeBaseRule.viewModel.uiState.value
        assertEquals(null, recovered.weatherIssue)
        assertEquals(CustomResult.Success, recovered.currentWeatherRefreshResult)
        assertEquals(homeBaseRule.testSuggestions, recovered.suggestions)
        coVerify(exactly = 1) { homeBaseRule.homeRepository.getCurrentWeather(false) }
    }
    @Test
    fun fetchCurrentWeather_geocoderError_keepsCurrentCoordinates() = runTest {
        homeBaseRule.apply {
            setupWeatherRepository(geocoderException = homeBaseRule.exception)
            setupHomeRepository(isSubscribed = false, generatedSuggestions = testSuggestions)
            setupViewModel()
            viewModel.handleIntent(HomeIntent.GetCurrentWeather)
            advance(this@runTest)
            assertEquals(CustomResult.Success, viewModel.uiState.value.currentWeatherFetchResult)
            assertEquals("Current location", viewModel.uiState.value.currentWeather?.locality)
            assertFalse(crashlyticsExceptionSlot.isCaptured)
        }
    }
    @Test
    fun fetchCurrentWeather_errorResponseStatus_error() = runTest {
        val status = HttpStatusCode.Forbidden
        homeBaseRule.apply {
            setupWeatherRepository(status = status)
            setupHomeRepository(isSubscribed = false)
            setupViewModel()
        }
        performErrorWeatherFetch(ClientRequestException::class.java.simpleName)
    }
    @Test
    fun fetchCurrentWeather_lastLocationException_error() = runTest {
        homeBaseRule.apply {
            setupWeatherRepository(lastLocationException = homeBaseRule.exception)
            setupHomeRepository(isSubscribed = false)
            setupViewModel()
        }
        performErrorWeatherFetch(homeBaseRule.exception.javaClass.simpleName)
    }
    private fun TestScope.performErrorWeatherFetch(message: String?) {
        homeBaseRule.viewModel.handleIntent(HomeIntent.GetCurrentWeather)
        homeBaseRule.advance(this)
        val exception = homeBaseRule.crashlyticsExceptionSlot.captured
        assertEquals(message, exception.message)
        assertEquals(null, exception.cause)

        assertEquals(null, homeBaseRule.viewModel.uiState.value.currentWeather)
        homeBaseRule.homeRepository.apply {
            coVerifyAll {
                cachedSnapshot()
                isSubscribed()
                calculateLimit(
                    isSubscribed = false,
                    refresh = false)
                getCurrentWeather(isLimitReached = false)
            }
            coVerifyAll(inverse = true) {
                generateSuggestions(isLimitReached = any(),
                    isSubscribed = false,
                    currentWeather = any())
                recordTimestamp()
            }
        }
    }
}
