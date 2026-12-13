package com.weathersync.features.home.viewModel

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.weathersync.R
import com.weathersync.common.MainDispatcherRule
import com.weathersync.common.TestException
import com.weathersync.common.utils.createDescendingTimestamps
import com.weathersync.common.weather.fetchedWeatherUnits
import com.weathersync.features.home.HomeBaseRule
import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.domain.HomeAdviceResult
import com.weathersync.features.home.getMockedWeather
import com.weathersync.features.home.presentation.HomeIntent
import com.weathersync.features.home.toCurrentWeather
import com.weathersync.features.home.toSuggestions
import com.weathersync.utils.CustomResult
import com.weathersync.utils.NullGeminiResponse
import com.weathersync.utils.ai.data.GenerationOptions
import io.ktor.client.plugins.ClientRequestException
import io.ktor.http.HttpStatusCode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class HomeSuggestionsViewModelTests {
    @get: Rule(order = 1)
    val homeBaseRule = HomeBaseRule()
    @get: Rule(order = 0)
    val dispatcherRule = MainDispatcherRule(homeBaseRule.testDispatcher)

    @Test
    fun generateSuggestions_generationException_error() = runTest {
        homeBaseRule.apply {
            setupHomeRepository(
                isSubscribed = false,
                httpStatusCode = HttpStatusCode.Forbidden)
            setupViewModel()
            viewModel.handleIntent(HomeIntent.GetCurrentWeather)
            advance(this@runTest)
        }
        assertTrue(homeBaseRule.viewModel.uiState.value.currentWeather != null)
        assertEquals(ClientRequestException::class.java.simpleName, homeBaseRule.crashlyticsExceptionSlot.captured.message)
        homeBaseRule.homeRepository.apply {
            coVerifyAll {
                cachedSnapshot()
                isSubscribed()
                calculateLimit(isSubscribed = false,
                    refresh = false)
                getCurrentWeather(isLimitReached = false)
                generateSuggestions(isLimitReached = false,
                    isSubscribed = false,
                    currentWeather = getMockedWeather(fetchedWeatherUnits).toCurrentWeather())
            }
            coVerifyAll(inverse = true) {
                recordTimestamp()
            }
        }
    }
    @Test
    fun generateSuggestions_emptyGeminiResponse() = runTest {
        homeBaseRule.apply {
            setupHomeRepository(isSubscribed = false)
            setupViewModel()
            viewModel.handleIntent(HomeIntent.GetCurrentWeather)
            advance(this@runTest)
        }
        assertEquals(getMockedWeather(fetchedWeatherUnits).toCurrentWeather(), homeBaseRule.viewModel.uiState.value.currentWeather)
        assertEquals(NullGeminiResponse::class.java.simpleName, homeBaseRule.crashlyticsExceptionSlot.captured.message)
        homeBaseRule.homeRepository.apply {
            coVerify { isSubscribed() }
            coVerify { calculateLimit(isSubscribed = false, refresh = false) }
            coVerify { getCurrentWeather(isLimitReached = false) }
            coVerify { generateSuggestions(
                isLimitReached = false,
                isSubscribed = false,
                currentWeather = getMockedWeather(fetchedWeatherUnits).toCurrentWeather()) }
            coVerify(inverse = true) {
                recordTimestamp()
            }
        }
    }

    @Test
    fun generateSuggestions_success() = runTest {
        homeBaseRule.viewModel.handleIntent(HomeIntent.GetCurrentWeather)
        homeBaseRule.advance(this)
        assertTrue(homeBaseRule.viewModel.uiState.value.currentWeather != null)
        assertTrue(!homeBaseRule.crashlyticsExceptionSlot.isCaptured)
        val suggestions = homeBaseRule.viewModel.uiState.value.suggestions
        assertEquals(homeBaseRule.testSuggestions.recommendedActivities, suggestions!!.recommendedActivities)
        assertEquals(homeBaseRule.testSuggestions.unrecommendedActivities, suggestions.unrecommendedActivities)
        assertEquals(homeBaseRule.testSuggestions.whatToBring, suggestions.whatToBring)
        homeBaseRule.homeRepository.apply {
            coVerify { isSubscribed() }
            coVerify { calculateLimit(isSubscribed = false, refresh = false) }
            coVerify { getCurrentWeather(isLimitReached = false) }
            coVerify { generateSuggestions(isLimitReached = false,
                isSubscribed = false,
                currentWeather = getMockedWeather(
                    fetchedWeatherUnits
                ).toCurrentWeather()) }
            coVerify { recordTimestamp() }
        }
    }
    @Test
    fun refreshKeepsValidAdviceWhenTimestampWriteFails() = runTest {
        coEvery { homeBaseRule.homeRepository.recordTimestamp() } throws TestException()
        homeBaseRule.viewModel.handleIntent(HomeIntent.RefreshCurrentWeather)
        homeBaseRule.advance(this)

        val state = homeBaseRule.viewModel.uiState.value
        assertEquals(CustomResult.Success, state.suggestionsGenerationResult)
        assertEquals(homeBaseRule.testSuggestions, state.suggestions)
        assertEquals(null, state.suggestionsError)
        coVerify(exactly = 1) { homeBaseRule.homeRepository.insertWeatherAndSuggestions(any(), homeBaseRule.testSuggestions) }
        coVerify(exactly = 1) { homeBaseRule.homeRepository.recordTimestamp() }
    }

    @Test
    fun refreshKeepsValidAdviceAndRecordsUsageWhenCacheWriteFails() = runTest {
        coEvery { homeBaseRule.homeRepository.insertWeatherAndSuggestions(any(), any()) } throws TestException()
        homeBaseRule.viewModel.handleIntent(HomeIntent.RefreshCurrentWeather)
        homeBaseRule.advance(this)

        val state = homeBaseRule.viewModel.uiState.value
        assertEquals(CustomResult.Success, state.suggestionsGenerationResult)
        assertEquals(homeBaseRule.testSuggestions, state.suggestions)
        assertEquals(null, state.suggestionsError)
        coVerify(exactly = 1) { homeBaseRule.homeRepository.recordTimestamp() }
    }

    @Test
    fun acceptedPartialAdviceIsCachedAndRecordedOnceThenReopenedWithoutGeneration() = runTest {
        useObservationClock()
        val partial = homeBaseRule.testSuggestions.copy(
            unrecommendedActivities = emptyList(),
            whatToBring = listOf("Bring a raincoat because")
        )
        val accepted = partial.copy(whatToBring = emptyList())
        val weather = getMockedWeather(fetchedWeatherUnits).toCurrentWeather()
        homeBaseRule.setupHomeRepository(isSubscribed = false, generatedSuggestions = partial)
        homeBaseRule.setupViewModel()

        homeBaseRule.viewModel.handleIntent(HomeIntent.GetCurrentWeather)
        homeBaseRule.advance(this)

        assertEquals(accepted, homeBaseRule.currentWeatherLocalDB.currentWeatherDao().getSuggestions())
        assertEquals(accepted, homeBaseRule.viewModel.uiState.value.suggestions)
        assertEquals(R.string.local_partial_home_advice, homeBaseRule.viewModel.uiState.value.suggestionsError)

        homeBaseRule.setupViewModel()
        homeBaseRule.viewModel.handleIntent(HomeIntent.GetCurrentWeather)
        homeBaseRule.advance(this)

        val reopened = homeBaseRule.viewModel.uiState.value
        assertEquals(accepted, reopened.suggestions)
        assertEquals(R.string.local_partial_home_advice, reopened.suggestionsError)
        assertEquals(CustomResult.Success, reopened.currentWeatherFetchResult)
        assertTrue(reopened.showingSavedWeather)
        homeBaseRule.homeRepository.apply {
            coVerify(exactly = 1) { isSubscribed() }
            coVerify(exactly = 1) { calculateLimit(false, false) }
            coVerify(exactly = 1) { getCurrentWeather(false) }
            coVerify(exactly = 1) { generateSuggestions(false, false, weather, false) }
            coVerify(exactly = 1) { insertWeatherAndSuggestions(weather, accepted) }
            coVerify(exactly = 1) { recordTimestamp() }
        }
        val model = homeBaseRule.aiClientProvider.getAIClient(false)
        coVerify(exactly = 1) { model.generate(ofType<GenerationOptions>()) }
    }

    @Test
    fun fullAdviceCacheHitAfterObservationFetchDoesNotRecordAnotherGeneration() = runTest {
        val weather = getMockedWeather(fetchedWeatherUnits).toCurrentWeather()
        homeBaseRule.currentWeatherLocalDB.currentWeatherDao().saveSnapshot(weather, homeBaseRule.testSuggestions)
        // Force the observation path so the repository cache-hit outcome is exercised too.
        coEvery { homeBaseRule.homeRepository.cachedSnapshot() } returns null

        homeBaseRule.viewModel.handleIntent(HomeIntent.GetCurrentWeather)
        homeBaseRule.advance(this)

        assertEquals(homeBaseRule.testSuggestions, homeBaseRule.viewModel.uiState.value.suggestions)
        assertEquals(CustomResult.Success, homeBaseRule.viewModel.uiState.value.suggestionsGenerationResult)
        homeBaseRule.homeRepository.apply {
            coVerify(exactly = 1) { generateSuggestions(false, false, weather, false) }
            coVerify(exactly = 0) { insertWeatherAndSuggestions(any(), any()) }
            coVerify(exactly = 0) { recordTimestamp() }
        }
        val model = homeBaseRule.aiClientProvider.getAIClient(false)
        coVerify(exactly = 0) { model.generate(ofType<GenerationOptions>()) }
    }

    @Test
    fun eachManualRefreshRegeneratesSameObservationDespiteHistoricalQuota() = runTest {
        val weather = getMockedWeather(fetchedWeatherUnits).toCurrentWeather()
        homeBaseRule.currentWeatherLocalDB.currentWeatherDao().saveSnapshot(weather, homeBaseRule.testSuggestions)
        homeBaseRule.setupLimitManager(
            timestamps = createDescendingTimestamps(homeBaseRule.regularLimitManagerConfig, homeBaseRule.testClock.millis()),
            timeApiStatusCode = HttpStatusCode.BadGateway
        )
        homeBaseRule.setupHomeRepository(isSubscribed = false, generatedSuggestions = homeBaseRule.testSuggestions)
        homeBaseRule.setupViewModel()

        repeat(2) {
            homeBaseRule.viewModel.handleIntent(HomeIntent.RefreshCurrentWeather)
            homeBaseRule.advance(this)
        }

        val state = homeBaseRule.viewModel.uiState.value
        assertEquals(CustomResult.Success, state.currentWeatherRefreshResult)
        assertEquals(CustomResult.Success, state.suggestionsGenerationResult)
        assertEquals(homeBaseRule.testSuggestions, state.suggestions)
        assertEquals(null, state.weatherIssue)
        assertEquals(false, state.limit.isReached)
        homeBaseRule.homeRepository.apply {
            coVerify(exactly = 2) { calculateLimit(false, true) }
            coVerify(exactly = 2) { getCurrentWeather(false) }
            coVerify(exactly = 2) { generateSuggestions(false, false, weather, true) }
            coVerify(exactly = 2) { insertWeatherAndSuggestions(weather, homeBaseRule.testSuggestions) }
            coVerify(exactly = 2) { recordTimestamp() }
        }
        val model = homeBaseRule.aiClientProvider.getAIClient(false)
        coVerify(exactly = 2) { model.generate(ofType<GenerationOptions>()) }
    }

    @Test
    fun refreshWhileGenerationIsInProgressDoesNotStartAnotherRequest() = runTest {
        val pending = CompletableDeferred<HomeAdviceResult>()
        coEvery { homeBaseRule.homeRepository.generateSuggestions(any(), any(), any(), any()) } coAnswers {
            pending.await()
        }
        homeBaseRule.viewModel.handleIntent(HomeIntent.RefreshCurrentWeather)
        homeBaseRule.advanceUntil(this) {
            homeBaseRule.viewModel.uiState.value.suggestionsGenerationResult == CustomResult.InProgress
        }

        assertEquals(CustomResult.InProgress, homeBaseRule.viewModel.uiState.value.currentWeatherRefreshResult)
        assertEquals(CustomResult.InProgress, homeBaseRule.viewModel.uiState.value.suggestionsGenerationResult)
        homeBaseRule.viewModel.handleIntent(HomeIntent.RefreshCurrentWeather)
        homeBaseRule.advanceUntil(this) {
            homeBaseRule.viewModel.uiState.value.suggestionsGenerationResult == CustomResult.InProgress
        }

        coVerify(exactly = 1) { homeBaseRule.homeRepository.generateSuggestions(any(), any(), any(), true) }
        coVerify(exactly = 0) { homeBaseRule.homeRepository.recordTimestamp() }
        pending.complete(HomeAdviceResult(homeBaseRule.testSuggestions, generated = true))
        homeBaseRule.advance(this)

        assertEquals(CustomResult.Success, homeBaseRule.viewModel.uiState.value.currentWeatherRefreshResult)
        coVerify(exactly = 1) { homeBaseRule.homeRepository.recordTimestamp() }
    }

    @Test
    fun stalledTimestampWriteReleasesRefreshAndAllowsNextGeneration() = runTest {
        coEvery { homeBaseRule.homeRepository.recordTimestamp() } coAnswers { awaitCancellation() }
        val startedAt = testScheduler.currentTime

        homeBaseRule.viewModel.handleIntent(HomeIntent.RefreshCurrentWeather)
        homeBaseRule.advance(this)

        val state = homeBaseRule.viewModel.uiState.value
        assertEquals(CustomResult.Success, state.currentWeatherRefreshResult)
        assertEquals(CustomResult.Success, state.suggestionsGenerationResult)
        assertEquals(homeBaseRule.testSuggestions, state.suggestions)
        assertEquals(null, state.suggestionsError)
        assertTrue(testScheduler.currentTime >= startedAt + 5_000)
        assertEquals(homeBaseRule.testSuggestions, homeBaseRule.currentWeatherLocalDB.currentWeatherDao().getSuggestions())

        homeBaseRule.viewModel.handleIntent(HomeIntent.RefreshCurrentWeather)
        homeBaseRule.advance(this)

        assertEquals(CustomResult.Success, homeBaseRule.viewModel.uiState.value.currentWeatherRefreshResult)
        coVerify(exactly = 2) { homeBaseRule.homeRepository.generateSuggestions(any(), any(), any(), true) }
        coVerify(exactly = 2) { homeBaseRule.homeRepository.recordTimestamp() }
        val model = homeBaseRule.aiClientProvider.getAIClient(false)
        coVerify(exactly = 2) { model.generate(ofType<GenerationOptions>()) }
    }

    private fun useObservationClock() {
        val weather = getMockedWeather(fetchedWeatherUnits).toCurrentWeather()
        homeBaseRule.testClock.setInstant(Instant.parse(weather.time))
    }

    @Test
    fun generateSuggestions_USLocale_accountLimitReached_localSuggestionsAreNull() = runTest {
        generateSuggestions_LimitReached(locale = Locale.US)
    }
    @Test
    fun generateSuggestions_UKLocale_accountLimitReached_localSuggestionsAreNull() = runTest {
        generateSuggestions_LimitReached(locale = Locale.UK)
    }
    @Test
    fun generateSuggestions_accountLimitReached_localSuggestionsAreNotNull() = runTest {
        useObservationClock()
        homeBaseRule.currentWeatherLocalDB.currentWeatherDao().apply {
            insertWeather(getMockedWeather(fetchedWeatherUnits).toCurrentWeather())
            insertSuggestions(homeBaseRule.testSuggestions)
        }
        val timestamps = createDescendingTimestamps(
            limitManagerConfig = homeBaseRule.regularLimitManagerConfig,
            currTimeMillis = homeBaseRule.testClock.millis()
        )
        homeBaseRule.apply {
            setupLimitManager(timestamps = timestamps)
            setupHomeRepository(isSubscribed = false)
            // The first read misses, then the allowance and observation paths see the fresh row.
            coEvery { homeRepository.cachedSnapshot() } returns null
            setupViewModel()
            viewModel.handleIntent(HomeIntent.GetCurrentWeather)
            advance(this@runTest)
        }
        assertEquals(homeBaseRule.testSuggestions, homeBaseRule.viewModel.uiState.value.suggestions)
        homeBaseRule.homeRepository.apply {
            coVerify { isSubscribed() }
            coVerify { calculateLimit(isSubscribed = false, refresh = false) }
            coVerify { getCurrentWeather(isLimitReached = true) }
            coVerify { generateSuggestions(isLimitReached = true,
                isSubscribed = false,
                currentWeather = getMockedWeather(
                    fetchedWeatherUnits
                ).toCurrentWeather()) }
            coVerify(inverse = true) {
                recordTimestamp()
            }
        }
        assertTrue(homeBaseRule.viewModel.uiState.value.limit.isReached)
    }

    private fun TestScope.generateSuggestions_LimitReached(locale: Locale) {
        val timestamps = createDescendingTimestamps(
            limitManagerConfig = homeBaseRule.regularLimitManagerConfig,
            currTimeMillis = homeBaseRule.testClock.millis()
        )
        homeBaseRule.apply {
            setupLimitManager(timestamps = timestamps)
            setupHomeRepository(isSubscribed = false)
            setupViewModel(locale = locale)
            viewModel.handleIntent(HomeIntent.GetCurrentWeather)
            advance(this@generateSuggestions_LimitReached)
        }
        assertEquals(null, homeBaseRule.viewModel.uiState.value.currentWeather)
        homeBaseRule.homeRepository.apply {
            coVerifyAll {
                cachedSnapshot()
                isSubscribed()
                calculateLimit(isSubscribed = false,
                    refresh = false)
                getCurrentWeather(isLimitReached = true)
            }
            coVerify(inverse = true) {
                generateSuggestions(isLimitReached = any(),
                    isSubscribed = false,
                    currentWeather = any())
                recordTimestamp()
            }
        }
        assertTrue(homeBaseRule.viewModel.uiState.value.limit.isReached)
        val nextUpdateDate = homeBaseRule.testHelper.assertNextUpdateTimeIsCorrect(
            receivedNextUpdateDateTime = homeBaseRule.viewModel.uiState.value.limit.nextUpdateDateTime,
            limitManagerConfig = homeBaseRule.regularLimitManagerConfig,
            timestamps = timestamps)
        assertEquals(nextUpdateDate.expectedNextUpdateDate.time, nextUpdateDate.receivedNextUpdateDate.time)
    }
}
