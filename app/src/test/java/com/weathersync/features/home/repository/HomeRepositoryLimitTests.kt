package com.weathersync.features.home.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.Timestamp
import com.google.firebase.firestore.AggregateSource
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import com.weathersync.common.MainDispatcherRule
import com.weathersync.common.TestException
import com.weathersync.common.mockTask
import com.weathersync.common.auth.mockAuth
import com.weathersync.common.auth.userId
import com.weathersync.common.testInterfaces.BaseLimitTest
import com.weathersync.common.utils.createDescendingTimestamps
import com.weathersync.common.weather.fetchedWeatherUnits
import com.weathersync.features.home.HomeBaseRule
import com.weathersync.features.home.data.db.HomeCache
import com.weathersync.features.home.getMockedWeather
import com.weathersync.features.home.toCurrentWeather
import com.weathersync.utils.subscription.IsSubscribed
import com.weathersync.utils.TimeAPI
import com.weathersync.utils.weather.limits.FirestoreLimitCollection
import com.weathersync.utils.weather.limits.GenerationType
import com.weathersync.utils.weather.limits.Limit
import com.weathersync.utils.weather.limits.LimitManager
import com.weathersync.utils.weather.limits.LimitManagerConfig
import io.ktor.client.plugins.ResponseException
import io.ktor.http.HttpStatusCode
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith


@RunWith(AndroidJUnit4::class)
class HomeRepositoryLimitTests: BaseLimitTest {
    @get: Rule(order = 1)
    val homeBaseRule = HomeBaseRule()
    @get: Rule(order = 0)
    val dispatcherRule = MainDispatcherRule(homeBaseRule.testDispatcher)

    @Test(expected = ResponseException::class)
    override fun calculateLimit_timeApiException() = runTest {
        homeBaseRule.setupLimitManager(timeApiStatusCode = HttpStatusCode.Forbidden)
        calculateLimit(isSubscribed = false)
    }

    @Test(expected = TestException::class)
    override fun calculateLimit_firestoreException() = runTest {
        homeBaseRule.setupLimitManager(exception = TestException("exception"))
        calculateLimit(isSubscribed = false)
    }

    @Test
    fun unavailableQuotaServerCannotAuthorizeFromAnEmptyCachedQuery() = runTest {
        val unavailable = FirebaseFirestoreException("Unavailable", FirebaseFirestoreException.Code.UNAVAILABLE)
        homeBaseRule.setupLimitManager(exception = unavailable)
        val query = homeBaseRule.limitManagerFirestore.collection(userId).document("limits")
            .collection(FirestoreLimitCollection.CURRENT_WEATHER_LIMITS.collectionName)
            .orderBy("timestamp", Query.Direction.DESCENDING).limit(GenerationType.CurrentWeather(false).historySize)
        every { query.get() } returns mockTask(mockk<QuerySnapshot> {
            every { documents } returns emptyList()
        })

        val failure = assertFailsWith<FirebaseFirestoreException> {
            calculateLimit(isSubscribed = false, refresh = false)
        }
        assertEquals(FirebaseFirestoreException.Code.UNAVAILABLE, failure.code)
        verify(exactly = 1) { query.get(Source.SERVER) }
        verify(exactly = 0) { query.get() }
    }

    @Test
    fun manualHomeRefreshDoesNotNeedTheClockQuotaServerOrCache() = runTest {
        val unavailable = FirebaseFirestoreException("Unavailable", FirebaseFirestoreException.Code.UNAVAILABLE)
        homeBaseRule.setupLimitManager(
            timestamps = listOf(Timestamp(Date(homeBaseRule.testClock.millis()))),
            exception = unavailable)
        val cache = mockk<HomeCache>()
        val networkClock = mockk<TimeAPI>()
        val manager = LimitManager(mockAuth(), homeBaseRule.limitManagerFirestore, cache,
            homeBaseRule.weatherUpdater, networkClock)

        for (subscribed in listOf(false, true)) repeat(3) {
            assertEquals(Limit(isReached = false), manager.calculateLimit(subscribed, GenerationType.CurrentWeather(true)))
        }

        coVerify(exactly = 0) { networkClock.getRealDateTime() }
        coVerify(exactly = 0) { cache.getWeather() }
        coVerify(exactly = 0) { cache.getSuggestions() }
        coVerify(exactly = 0) { cache.readSnapshot() }
        val query = homeBaseRule.limitManagerFirestore.collection(userId).document("limits")
            .collection(FirestoreLimitCollection.CURRENT_WEATHER_LIMITS.collectionName)
            .orderBy("timestamp", Query.Direction.DESCENDING).limit(GenerationType.CurrentWeather(false).historySize)
        verify(exactly = 0) { query.get(Source.SERVER) }
        verify(exactly = 0) { query.get() }
    }

    @Test
    fun automaticHomeUpdatesForEitherTierWaitTwoHoursFromTheLastUpdate() = runTest {
        val updatedAt = homeBaseRule.testClock.millis()
        val timestamps = listOf(Timestamp(Date(updatedAt)))
        val interval = TimeUnit.HOURS.toMillis(2)
        homeBaseRule.setupLimitManager(timestamps = timestamps)

        for (subscribed in listOf(false, true)) {
            val immediate = calculateLimit(isSubscribed = subscribed, refresh = false)
            assertTrue(immediate.isReached)
            assertEquals(Date(updatedAt + interval), immediate.nextUpdateDateTime)
        }

        homeBaseRule.testClock.advanceBy(interval - 1)
        homeBaseRule.setupLimitManager(timestamps = timestamps)
        for (subscribed in listOf(false, true)) {
            val justBeforeRelease = calculateLimit(isSubscribed = subscribed, refresh = false)
            assertTrue(justBeforeRelease.isReached)
            assertEquals(Date(updatedAt + interval), justBeforeRelease.nextUpdateDateTime)
        }

        homeBaseRule.testClock.advanceBy(1)
        homeBaseRule.setupLimitManager(timestamps = timestamps)
        for (subscribed in listOf(false, true)) {
            val released = calculateLimit(isSubscribed = subscribed, refresh = false)
            assertFalse(released.isReached)
            assertEquals(null, released.nextUpdateDateTime)
        }
    }

    @Test
    fun previousBurstUpdatesWaitTwoHoursFromTheMostRecentUpdate() = runTest {
        val now = homeBaseRule.testClock.millis()
        val recent = now - TimeUnit.MINUTES.toMillis(30)
        val older = now - TimeUnit.MINUTES.toMillis(90)
        homeBaseRule.setupLimitManager(timestamps = listOf(Timestamp(Date(recent)), Timestamp(Date(older))))

        val limit = calculateLimit(isSubscribed = false, refresh = false)

        assertTrue(limit.isReached)
        assertEquals(Date(recent + TimeUnit.HOURS.toMillis(2)), limit.nextUpdateDateTime)
    }

    @Test
    fun automaticHomeIntervalDoesNotChangePlannerQuotas() = runTest {
        val home = GenerationType.CurrentWeather(false)
        val planner = GenerationType.ActivityRecommendations
        assertEquals(LimitManagerConfig(1, 2), home.regularLimitManagerConfig)
        assertEquals(LimitManagerConfig(1, 2), home.premiumLimitManagerConfig)
        assertEquals(LimitManagerConfig(2, 6), planner.regularLimitManagerConfig)
        assertEquals(LimitManagerConfig(8, 6), planner.premiumLimitManagerConfig)
        homeBaseRule.setupLimitManager(timestamps = listOf(Timestamp(Date(homeBaseRule.testClock.millis()))))

        assertTrue(calculateLimit(isSubscribed = true, refresh = false).isReached)
        assertFalse(homeBaseRule.limitManager.calculateLimit(false, planner).isReached)
        assertFalse(homeBaseRule.limitManager.calculateLimit(true, planner).isReached)
    }

    @Test
    override fun limitReached_notSubscribed_isLimitCorrect() = runTest {
        calculateReachedLimit(
            isSubscribed = false,
            timestamps = createDescendingTimestamps(
                limitManagerConfig = homeBaseRule.regularLimitManagerConfig,
                currTimeMillis = homeBaseRule.testClock.millis()))
    }
    @Test
    override fun limitReached_isSubscribed_isLimitCorrect() = runTest {
        calculateReachedLimit(
            isSubscribed = true,
            timestamps = createDescendingTimestamps(
                limitManagerConfig = homeBaseRule.premiumLimitManagerConfig,
                currTimeMillis = homeBaseRule.testClock.millis())
        )
    }
    @Test
    override fun deleteOutdatedTimestamps_isSubscribed_success() = runTest {
        deleteOutdatedTimestampsUtil(isSubscribed = true)
    }

    @Test
    override fun deleteOutdatedTimestamps_notSubscribed_success() = runTest {
        deleteOutdatedTimestampsUtil(isSubscribed = false)
    }
    @Test
    fun weatherRecentlyInserted_notRefresh_localWeatherLimitReached() = runTest {
        val dao = homeBaseRule.currentWeatherLocalDB.currentWeatherDao()
        assertEquals(null, dao.getWeather())

        val observed = java.time.LocalDateTime.now(homeBaseRule.testClock).minusMinutes(5)
        dao.saveSnapshot(getMockedWeather(fetchedWeatherUnits).toCurrentWeather().copy(time = observed.toString()), homeBaseRule.testSuggestions)
        val secondLimit = calculateLimit(isSubscribed = true)
        coVerify { homeBaseRule.weatherUpdater.isLocalWeatherFresh(any()) }
        // verify that the remote limits check was not performed if local weather is fresh
        val ref = homeBaseRule.limitManagerFirestore.collection(userId).document("limits")
        coVerify(inverse = true) { ref.collection(FirestoreLimitCollection.CURRENT_WEATHER_LIMITS.collectionName) }
        assertTrue(secondLimit.isReached)
    }
    @Test
    fun weatherRecentlyInserted_refresh_localWeatherLimitNotReached() = runTest {
        val dao = homeBaseRule.currentWeatherLocalDB.currentWeatherDao()
        assertEquals(null, dao.getWeather())

        dao.insertWeather(getMockedWeather(fetchedWeatherUnits).toCurrentWeather())
        val secondLimit = calculateLimit(isSubscribed = true,
            refresh = true)
        // verify that local limits check was not performed
        coVerify(inverse = true) { homeBaseRule.weatherUpdater.isLocalWeatherFresh(any()) }
        // A manual refresh has no remote or local quota check.
        coVerify(inverse = true) { homeBaseRule.limitManagerFirestore.collection(userId).document("limits")
            .collection(FirestoreLimitCollection.CURRENT_WEATHER_LIMITS.collectionName)}
        assertFalse(secondLimit.isReached)
    }

    @Test
    fun localWeatherNotRecentlyInserted_localWeatherLimitNotReached() = runTest {
        localWeatherNotRecentlyInsertedUtility(isSubscribed = false)
    }
    @Test
    fun localWeatherNotRecentlyInserted_isSubscribed_localWeatherLimitNotReached() = runTest {
        localWeatherNotRecentlyInsertedUtility(isSubscribed = true)
    }

    @Test
    override fun recordTimestamp_success() = runTest {
        homeBaseRule.homeRepository.recordTimestamp()
        val ref = homeBaseRule.limitManagerFirestore.collection(userId).document("limits").collection(FirestoreLimitCollection.CURRENT_WEATHER_LIMITS.collectionName)
        coVerify {
            homeBaseRule.limitManager.recordTimestamp(GenerationType.CurrentWeather(null))
            ref.add(any<Map<String, FieldValue>>())
        }
    }

    private suspend fun deleteOutdatedTimestampsUtil(isSubscribed: IsSubscribed) {
        val limitManagerConfig = homeBaseRule.let {
            if (isSubscribed) it.premiumLimitManagerConfig else it.regularLimitManagerConfig
        }
        val timestamps = createDescendingTimestamps(
            limitManagerConfig = limitManagerConfig,
            currTimeMillis = homeBaseRule.testClock.millis())
        homeBaseRule.setupLimitManager(timestamps = timestamps)
        calculateLimit(isSubscribed = isSubscribed)

        homeBaseRule.testClock.advanceLimitBy(limitManagerConfig = limitManagerConfig)
        // delete outdated timestamps after advancing current clock (which is used to get server timestamp in tests)
        homeBaseRule.setupLimitManager(timestamps = timestamps)
        calculateLimit(isSubscribed = isSubscribed)

        verifyOutdatedTimestampsDeletion(
            collection = FirestoreLimitCollection.CURRENT_WEATHER_LIMITS,
            testClock = homeBaseRule.testClock,
            timestamps = timestamps,
            limitManagerFirestore = homeBaseRule.limitManagerFirestore,
            limitManagerConfig = limitManagerConfig
        )
    }

    private suspend fun localWeatherNotRecentlyInsertedUtility(isSubscribed: IsSubscribed) {
        val dao = homeBaseRule.currentWeatherLocalDB.currentWeatherDao()
        val firstLimit = calculateLimit(isSubscribed)
        // since weather is null, weather updater will not be called during limit calculations
        coVerify(inverse = true) { homeBaseRule.weatherUpdater.isLocalWeatherFresh(any()) }
        assertFalse(firstLimit.isReached)

        val currTime = LocalDateTime.ofInstant(homeBaseRule.testClock.instant(), ZoneId.systemDefault())
        dao.insertWeather(getMockedWeather(fetchedWeatherUnits).toCurrentWeather().copy(time = currTime.format(DateTimeFormatter.ISO_DATE_TIME)))
        homeBaseRule.testClock.advanceBy((homeBaseRule.weatherUpdater.minutes*60*1000).toLong())
        val secondLimit = calculateLimit(isSubscribed)
        coVerify { homeBaseRule.weatherUpdater.isLocalWeatherFresh(any()) }
        assertFalse(secondLimit.isReached)
    }

    suspend fun calculateReachedLimit(
        isSubscribed: IsSubscribed,
        timestamps: List<Timestamp>,
        refresh: Boolean = false
    ): Limit {
        homeBaseRule.setupLimitManager(timestamps = timestamps)
        val limit = calculateLimit(
            isSubscribed = isSubscribed,
            refresh = refresh)
        homeBaseRule.testHelper.assertNextUpdateTimeIsCorrect(
            receivedNextUpdateDateTime = limit.nextUpdateDateTime,
            limitManagerConfig = homeBaseRule.let { if (isSubscribed) it.premiumLimitManagerConfig else it.regularLimitManagerConfig },
            timestamps = timestamps)
        assertTrue(limit.isReached)
        return limit
    }

    suspend fun calculateLimit(
        isSubscribed: IsSubscribed,
        refresh: Boolean = false): Limit {
        homeBaseRule.setupHomeRepository(isSubscribed = isSubscribed)
        val limit = homeBaseRule.homeRepository.calculateLimit(
            isSubscribed = isSubscribed,
            refresh = refresh)
        coVerify { homeBaseRule.limitManager.calculateLimit(
            isSubscribed = isSubscribed,
            generationType = GenerationType.CurrentWeather(refresh)) }
        return limit
    }
}
