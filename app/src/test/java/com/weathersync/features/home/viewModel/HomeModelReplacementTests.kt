package com.weathersync.features.home.viewModel

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.Timestamp
import com.weathersync.common.MainDispatcherRule
import com.weathersync.common.auth.mockAuth
import com.weathersync.common.auth.userId
import com.weathersync.common.utils.mockLimitManagerFirestore
import com.weathersync.common.utils.mockSubscriptionManager
import com.weathersync.common.weather.fetchedWeatherUnits
import com.weathersync.common.weather.mockEngine
import com.weathersync.features.home.HomeBaseRule
import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.data.db.AccountHomeCache
import com.weathersync.features.home.data.db.HomeContext
import com.weathersync.features.home.data.db.HomeSnapshot
import com.weathersync.features.home.data.db.HomeSnapshotDao
import com.weathersync.features.home.domain.CurrentWeatherRepository
import com.weathersync.features.home.domain.HOME_ADVICE_VERSION
import com.weathersync.features.home.domain.HomeAIRepository
import com.weathersync.features.home.domain.HomeRepository
import com.weathersync.features.home.getMockedWeather
import com.weathersync.features.home.presentation.HomeIntent
import com.weathersync.features.home.presentation.HomeViewModel
import com.weathersync.features.home.toCurrentWeather
import com.weathersync.utils.TimeAPI
import com.weathersync.utils.ai.AIClient
import com.weathersync.utils.ai.AIClientProvider
import com.weathersync.utils.weather.limits.GenerationType
import com.weathersync.utils.weather.limits.LimitManager
import io.ktor.http.HttpStatusCode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime
import java.util.Date

@RunWith(AndroidJUnit4::class)
class HomeModelReplacementTests {
    @get:Rule(order = 1) val home = HomeBaseRule()
    @get:Rule(order = 0) val dispatcher = MainDispatcherRule(home.testDispatcher)

    @Test fun replacementWithinCooldownUsesFreshObservationOnce() = checkReplacement(fresh = true)

    @Test fun replacingModelAndChangingUnitsWithinCooldownStillGeneratesOnlyOnce() =
        checkReplacement(fresh = true, changeUnits = true)

    @Test fun replacementWithExpiredObservationFetchesWeatherBeforeInference() = checkReplacement(fresh = false)

    @Test fun previousAdviceContractRegeneratesOnceWithSameInstalledModel() = checkReplacement(
        fresh = true, previousVersion = "home-advice-5", currentModel = "584417280-100"
    )

    private fun checkReplacement(
        fresh: Boolean,
        changeUnits: Boolean = false,
        previousVersion: String = HOME_ADVICE_VERSION,
        currentModel: String = "2588147712-200"
    ) = runTest {
        val now = LocalDateTime.now(home.testClock)
        val saved = getMockedWeather(fetchedWeatherUnits).toCurrentWeather()
            .copy(time = now.minusMinutes(if (fresh) 15L else 121L).toString())
        val original = if (changeUnits) saved.copy(tempUnit = "°F", temp = 68.0,
            windSpeedUnit = "km/h", windSpeed = 24.14) else saved
        val latest = saved.copy(time = now.toString(), temp = 5.0)
        val dao = object : HomeSnapshotDao {
            var row: HomeSnapshot? = null
            override suspend fun get(owner: String) = row?.takeIf { it.owner == owner }
            override suspend fun put(snapshot: HomeSnapshot) { row = snapshot }
        }
        var key = HomeContext.key(userId, previousVersion, "en", 0, "584417280-100")
        AccountHomeCache(dao, userId) { key }.saveSnapshot(original, Suggestions(whatToBring = listOf("Old tip")))
        key = HomeContext.key(userId, HOME_ADVICE_VERSION, "en", if (changeUnits) 1L else 0L, currentModel)
        val cache = AccountHomeCache(dao, userId) { key }
        assertNull(cache.getSuggestions())
        assertTrue(requireNotNull(cache.readSnapshot()).adviceGeneratorChanged)

        val serverNow = Date(home.testClock.millis())
        val time = mockk<TimeAPI>()
        coEvery { time.getRealDateTime() } returns serverNow
        val firestore = mockLimitManagerFirestore(listOf(Timestamp(serverNow)), null)
        val limits = LimitManager(mockAuth(), firestore, cache, home.weatherUpdater, time)
        val weather = mockk<CurrentWeatherRepository>()
        val cachedWeather = CurrentWeatherRepository(
            mockEngine(HttpStatusCode.OK, getMockedWeather(fetchedWeatherUnits)),
            mockk(), cache, home.weatherUnitsManager
        )
        coEvery { weather.getCurrentWeather(true) } coAnswers { cachedWeather.getCurrentWeather(true) }
        coEvery { weather.getCurrentWeather(false) } coAnswers {
            cache.saveObservation(latest)
            latest
        }
        val model = mockk<AIClient>()
        coEvery { model.generate(any()) } returns Json.encodeToString(home.testSuggestions)
        val repository = HomeRepository(limits, mockSubscriptionManager(false), weather,
            HomeAIRepository(AIClientProvider(model), cache), home.testDispatcher)
        // The real ads DataStore writes on Dispatchers.IO, outside the test scheduler.
        val analytics = home.testHelper.getAnalyticsManager(mockk(relaxed = true))
        fun openHome() = HomeViewModel(repository, analytics, mockk(relaxed = true),
            home.subscriptionInfoDatastore, home.weatherUpdater).also {
            it.handleIntent(HomeIntent.GetCurrentWeather)
            testScheduler.advanceUntilIdle()
        }

        val expected = if (fresh) saved else latest
        val first = openHome().uiState.value
        assertEquals(expected, first.currentWeather)
        assertEquals(home.testSuggestions, first.suggestions)
        assertFalse(requireNotNull(cache.readSnapshot()).adviceGeneratorChanged)
        val reopened = openHome().uiState.value
        assertEquals(expected, reopened.currentWeather)
        assertEquals(home.testSuggestions, reopened.suggestions)
        coVerify(exactly = 1) { weather.getCurrentWeather(fresh) }
        coVerify(exactly = 0) { weather.getCurrentWeather(!fresh) }
        coVerify(exactly = 1) { model.generate(any()) }
        coVerify(exactly = 0) { time.getRealDateTime() }

        // Changing units or language leaves the automatic cooldown in force.
        key = HomeContext.key(userId, HOME_ADVICE_VERSION, "pl", 1, currentModel)
        assertNull(cache.getSuggestions())
        assertFalse(requireNotNull(cache.readSnapshot()).adviceGeneratorChanged)
        assertTrue(limits.calculateLimit(false, GenerationType.CurrentWeather(false)).isReached)
        coVerify(exactly = 1) { time.getRealDateTime() }
    }
}
