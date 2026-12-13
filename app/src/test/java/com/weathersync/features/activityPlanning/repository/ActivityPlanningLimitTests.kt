package com.weathersync.features.activityPlanning.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.Transaction
import com.weathersync.common.MainDispatcherRule
import com.weathersync.common.TestException
import com.weathersync.common.auth.mockAuth
import com.weathersync.common.auth.userId
import com.weathersync.common.mockTask
import com.weathersync.common.testInterfaces.BaseLimitTest
import com.weathersync.common.utils.createDescendingTimestamps
import com.weathersync.features.activityPlanning.ActivityPlanningBaseRule
import com.weathersync.utils.subscription.IsSubscribed
import com.weathersync.utils.weather.limits.FirestoreLimitCollection
import com.weathersync.utils.weather.limits.GenerationType
import com.weathersync.utils.weather.limits.Limit
import com.weathersync.utils.weather.limits.LimitManager
import io.ktor.client.plugins.ResponseException
import io.ktor.http.HttpStatusCode
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.Date
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ActivityPlanningLimitTests: BaseLimitTest {
    @get: Rule(order = 1)
    val activityPlanningBaseRule = ActivityPlanningBaseRule()
    @get: Rule(order = 0)
    val dispatcherRule = MainDispatcherRule(activityPlanningBaseRule.testDispatcher)

    @Test(expected = ResponseException::class)
    override fun calculateLimit_timeApiException() = runTest {
        activityPlanningBaseRule.setupLimitManager(timeApiStatusCode = HttpStatusCode.Forbidden)
        calculateLimit(isSubscribed = false)
    }
    @Test(expected = TestException::class)
    override fun calculateLimit_firestoreException() = runTest {
        activityPlanningBaseRule.setupLimitManager(exception = TestException("exception"))
        calculateLimit(isSubscribed = false)
    }

    @Test
    override fun limitReached_notSubscribed_isLimitCorrect() = runTest {
        calculateReachedLimit(
            isSubscribed = false,
            timestamps = createDescendingTimestamps(
                limitManagerConfig = activityPlanningBaseRule.regularLimitManagerConfig,
                currTimeMillis = activityPlanningBaseRule.testClock.millis())
        )
    }

    @Test
    override fun limitReached_isSubscribed_isLimitCorrect() = runTest {
        calculateReachedLimit(
            isSubscribed = true,
            timestamps = createDescendingTimestamps(
                limitManagerConfig = activityPlanningBaseRule.premiumLimitManagerConfig,
                currTimeMillis = activityPlanningBaseRule.testClock.millis())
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
    override fun recordTimestamp_success() = runTest {
        val requestId = UUID.randomUUID()
        val firestore = activityPlanningBaseRule.limitManagerFirestore
        val events = firestore.collection(userId).document("limits")
            .collection(FirestoreLimitCollection.ACTIVITY_RECOMMENDATIONS_LIMITS.collectionName)
        val record = mockk<DocumentReference>()
        every { events.document(requestId.toString()) } returns record
        val transaction = mockk<Transaction>()
        val existing = mockk<DocumentSnapshot>()
        every { existing.exists() } returnsMany listOf(false, true)
        every { transaction.get(record) } returns existing
        every { transaction.set(record, any()) } returns transaction
        every { firestore.runTransaction(any<Transaction.Function<Unit>>()) } answers {
            firstArg<Transaction.Function<Unit>>().apply(transaction)
            mockTask(Unit)
        }
        repeat(2) { activityPlanningBaseRule.activityPlanningRepository.recordTimestamp(requestId) }
        coVerify(exactly = 2) { activityPlanningBaseRule.limitManager.recordPlan(requestId) }
        verify(exactly = 2) { events.document(requestId.toString()) }
        verify(exactly = 2) { transaction.get(record) }
        verify(exactly = 1) { transaction.set(record, any()) }
    }

    @Test
    fun twoUsesAtNineAndTenReleaseFirstSlotAtFifteen() = runTest {
        val hour = TimeUnit.HOURS.toMillis(1)
        val clock = activityPlanningBaseRule.testClock
        val start = clock.millis()
        val uses = listOf(10L, 9L).map { Timestamp(Date(start + it * hour)) }
        clock.advanceBy(15 * hour - 1)
        activityPlanningBaseRule.setupLimitManager(timestamps = uses)
        val blocked = calculateLimit(isSubscribed = false)
        assertTrue(blocked.isReached)
        assertEquals(Date(start + 15 * hour), blocked.nextUpdateDateTime)

        clock.advanceBy(1)
        activityPlanningBaseRule.setupLimitManager(timestamps = uses)
        assertFalse(calculateLimit(isSubscribed = false).isReached)
        val batch = activityPlanningBaseRule.limitManagerFirestore.batch()
        verify(exactly = 1) { batch.delete(any()) }
    }

    @Test
    fun downgradeUsesTheSecondMostRecentEventEvenWithMoreActiveUses() = runTest {
        val now = activityPlanningBaseRule.testClock.millis()
        val hour = TimeUnit.HOURS.toMillis(1)
        val uses = listOf(0L, 1L, 3L, 5L).map { Timestamp(Date(now - it * hour)) }
        activityPlanningBaseRule.setupLimitManager(timestamps = uses)
        assertEquals(Date(now + 5 * hour), calculateLimit(isSubscribed = false).nextUpdateDateTime)
        assertFalse(calculateLimit(isSubscribed = true).isReached)
    }

    @Test
    fun signedOutSessionCannotCheckOrChargePlannerQuota() = runTest {
        val auth = mockAuth()
        val firestore = activityPlanningBaseRule.limitManagerFirestore
        val manager = LimitManager(auth, firestore, mockk(), mockk(), mockk())
        auth.signOut()
        assertFailsWith<IllegalStateException> {
            manager.calculateLimit(false, GenerationType.ActivityRecommendations)
        }
        assertFailsWith<IllegalStateException> { manager.recordPlan(UUID.randomUUID()) }
        verify(exactly = 0) { firestore.runTransaction(any<Transaction.Function<Unit>>()) }
    }

    private suspend fun deleteOutdatedTimestampsUtil(isSubscribed: IsSubscribed) {
        val timestamps = createDescendingTimestamps(
            limitManagerConfig = activityPlanningBaseRule.let {
                if (isSubscribed) it.premiumLimitManagerConfig else it.regularLimitManagerConfig
            },
            currTimeMillis = activityPlanningBaseRule.testClock.millis())
        activityPlanningBaseRule.setupLimitManager(timestamps = timestamps)
        calculateLimit(isSubscribed = isSubscribed)

        activityPlanningBaseRule.testClock.advanceLimitBy(limitManagerConfig = activityPlanningBaseRule.let {
            if (isSubscribed) it.premiumLimitManagerConfig else it.regularLimitManagerConfig
        })
        activityPlanningBaseRule.setupLimitManager(timestamps = timestamps)
        calculateLimit(isSubscribed = isSubscribed)

        verifyOutdatedTimestampsDeletion(
            collection = FirestoreLimitCollection.ACTIVITY_RECOMMENDATIONS_LIMITS,
            testClock = activityPlanningBaseRule.testClock,
            timestamps = timestamps,
            limitManagerFirestore = activityPlanningBaseRule.limitManagerFirestore,
            limitManagerConfig = activityPlanningBaseRule.regularLimitManagerConfig
        )
    }

    suspend fun calculateReachedLimit(
        isSubscribed: IsSubscribed,
        timestamps: List<Timestamp>
    ): Limit {
        activityPlanningBaseRule.setupLimitManager(timestamps = timestamps)
        val limit = calculateLimit(isSubscribed = isSubscribed)
        activityPlanningBaseRule.testHelper.assertNextUpdateTimeIsCorrect(
            receivedNextUpdateDateTime = limit.nextUpdateDateTime,
            limitManagerConfig = activityPlanningBaseRule.let {
                if (isSubscribed) it.premiumLimitManagerConfig else it.regularLimitManagerConfig
            },
            timestamps = timestamps)
        assertTrue(limit.isReached)
        coVerify { activityPlanningBaseRule.limitManager.calculateLimit(
            isSubscribed = isSubscribed,
            generationType = GenerationType.ActivityRecommendations) }
        return limit
    }

    suspend fun calculateLimit(isSubscribed: IsSubscribed): Limit {
        activityPlanningBaseRule.setupActivityPlanningRepository(isSubscribed = isSubscribed)
        val limit = activityPlanningBaseRule.activityPlanningRepository.calculateLimit(isSubscribed)
        return limit
    }
}
