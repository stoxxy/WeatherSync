package com.weathersync.common.testInterfaces

import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import com.weathersync.common.TestClock
import com.weathersync.common.TestException
import com.weathersync.common.auth.userId
import com.weathersync.utils.weather.limits.FirestoreLimitCollection
import com.weathersync.utils.weather.limits.GenerationType
import com.weathersync.utils.weather.limits.LimitManagerConfig
import io.ktor.client.plugins.ResponseException
import io.mockk.verify
import kotlinx.coroutines.tasks.await
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.TimeUnit

interface BaseLimitTest {
    @Test(expected = ResponseException::class)
    fun calculateLimit_timeApiException()
    @Test(expected = TestException::class)
    fun calculateLimit_firestoreException()

    @Test
    fun limitReached_notSubscribed_isLimitCorrect()
    @Test
    fun limitReached_isSubscribed_isLimitCorrect()

    @Test
    fun deleteOutdatedTimestamps_notSubscribed_success()
    @Test
    fun deleteOutdatedTimestamps_isSubscribed_success()

    @Test
    fun recordTimestamp_success()

    /**
     * verifies that **all** timestamps are outdated and deleted
     */
    suspend fun verifyOutdatedTimestampsDeletion(
        collection: FirestoreLimitCollection,
        testClock: TestClock,
        timestamps: List<Timestamp>,
        limitManagerFirestore: FirebaseFirestore,
        limitManagerConfig: LimitManagerConfig
    ) {
        val duration = TimeUnit.HOURS.toMillis(limitManagerConfig.durationInHours.toLong())
        assertTrue(timestamps.all { it.toDate().time <= testClock.millis() - duration })
        val type = when (collection) {
            FirestoreLimitCollection.CURRENT_WEATHER_LIMITS -> GenerationType.CurrentWeather(false)
            FirestoreLimitCollection.ACTIVITY_RECOMMENDATIONS_LIMITS -> GenerationType.ActivityRecommendations
        }
        val ref = limitManagerFirestore.collection(userId).document("limits")
            .collection(collection.collectionName)
            .orderBy("timestamp", Query.Direction.DESCENDING).limit(type.historySize)

        val batch = limitManagerFirestore.batch()
        verify(exactly = 1) { ref.get(Source.SERVER) }
        val docs = ref.get(Source.SERVER).await().documents
        assertEquals(timestamps.size, docs.size)
        verify(exactly = timestamps.size) { batch.delete(any()) }
    }
}
