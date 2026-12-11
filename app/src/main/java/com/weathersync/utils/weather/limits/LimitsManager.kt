package com.weathersync.utils.weather.limits

import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.AggregateSource
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import com.weathersync.features.home.domain.WeatherUpdater
import com.weathersync.features.home.data.hasAdvice
import com.weathersync.features.home.data.db.HomeCache
import com.weathersync.utils.TimeAPI
import com.weathersync.utils.subscription.IsSubscribed
import kotlinx.coroutines.tasks.await
import java.util.Date
import java.util.concurrent.TimeUnit

sealed class GenerationType(
    val regularLimitManagerConfig: LimitManagerConfig,
    val premiumLimitManagerConfig: LimitManagerConfig
) {
    data class CurrentWeather(val refresh: Boolean?): GenerationType(
        regularLimitManagerConfig = LimitManagerConfig(1, 2),
        premiumLimitManagerConfig = LimitManagerConfig(1, 2)
    )
    data object ActivityRecommendations: GenerationType(
        regularLimitManagerConfig = LimitManagerConfig(2, 6),
        premiumLimitManagerConfig = LimitManagerConfig(8, 6)
    )
}
data class Limit(
    val isReached: Boolean,
    val nextUpdateDateTime: Date? = null
)

/**
 * @param count specifies the max amount of times an operation can be performed within a certain time period (durationInHours)
 * @param durationInHours specifies the time period (from current time) within which the limit should be calculated
 */
data class LimitManagerConfig(
    val count: Int,
    val durationInHours: Int
)

enum class FirestoreLimitCollection(val collectionName: String) {
    CURRENT_WEATHER_LIMITS("currentWeatherLimits"),
    ACTIVITY_RECOMMENDATIONS_LIMITS("activityRecommendationsLimits")
}

class LimitManager(
    auth: FirebaseAuth,
    private val firestore: FirebaseFirestore,
    private val currentWeatherDAO: HomeCache,
    private val weatherUpdater: WeatherUpdater,
    private val timeAPI: TimeAPI
) {
    private val limitsDoc = firestore.collection(auth.currentUser!!.uid).document("limits")

    suspend fun calculateLimit(isSubscribed: IsSubscribed,
                               generationType: GenerationType
    ): Limit {
        // A deliberate Home refresh is unrestricted; timestamps only pace automatic updates.
        if (generationType is GenerationType.CurrentWeather && generationType.refresh == true) {
            return Limit(isReached = false)
        }
        if (generationType is GenerationType.CurrentWeather && generationType.refresh == false) {
            val saved = currentWeatherDAO.readSnapshot()
            // Regenerate once for a new advice contract or installed model. The resulting
            // snapshot carries the current generator revision through the usual cooldown.
            if (saved?.adviceGeneratorChanged == true) return Limit(isReached = false)
            val fresh = saved?.weather?.time?.let(weatherUpdater::isLocalWeatherFresh) == true
            if (fresh && saved?.suggestions.hasAdvice()) return Limit(isReached = true)
        }
        val realDateTime = timeAPI.getRealDateTime()
        val currentTime = Timestamp(realDateTime)
        val ref = when (generationType) {
            is GenerationType.CurrentWeather -> limitsDoc.collection(FirestoreLimitCollection.CURRENT_WEATHER_LIMITS.collectionName)
            is GenerationType.ActivityRecommendations -> limitsDoc.collection(FirestoreLimitCollection.ACTIVITY_RECOMMENDATIONS_LIMITS.collectionName)
        }
        return ref.manageLimits(isSubscribed = isSubscribed,
            currentTime = currentTime,
            generationType = generationType)
    }
    private suspend fun CollectionReference.manageLimits(
        isSubscribed: IsSubscribed,
        currentTime: Timestamp,
        generationType: GenerationType
    ): Limit {
        val limitManagerConfig = if (isSubscribed) generationType.premiumLimitManagerConfig
        else generationType.regularLimitManagerConfig

        val duration = TimeUnit.HOURS.toMillis(limitManagerConfig.durationInHours.toLong())
        val timeBefore = Date(currentTime.toDate().time - duration)

        val querySnapshot = this.orderBy("timestamp", Query.Direction.DESCENDING)
            .get(Source.SERVER).await()

        val timestampsAfter = querySnapshot.documents.filter { it.getTimestamp("timestamp")?.toDate()?.after(timeBefore) ?: false}
        val timestampsBefore = querySnapshot.documents.filter { it.getTimestamp("timestamp")?.toDate()?.before(timeBefore) ?: false }
        val countAfter = timestampsAfter.size

        deleteDocs(timestampsBefore)

        if (countAfter >= limitManagerConfig.count) {
            val lastTimestamp = timestampsAfter.firstOrNull()?.getTimestamp("timestamp")
                ?.toDate()?.time ?: return Limit(isReached = false)
            // add "durationInHours" hours to the last (most recent) timestamp
            val nextUpdateDateTime = Date(lastTimestamp + duration)
            return Limit(isReached = true, nextUpdateDateTime = nextUpdateDateTime)
        } else return Limit(isReached = false)
    }

    private suspend fun deleteDocs(docs: List<DocumentSnapshot>) {
        if (docs.isNotEmpty()) {
            val batch = firestore.batch()
            docs.forEach { doc -> batch.delete(doc.reference) }
            batch.commit().await()
        }
    }

    suspend fun recordTimestamp(generationType: GenerationType) {
        when (generationType) {
            is GenerationType.CurrentWeather -> limitsDoc.collection(FirestoreLimitCollection.CURRENT_WEATHER_LIMITS.collectionName).addTimestamp()
            is GenerationType.ActivityRecommendations -> limitsDoc.collection(FirestoreLimitCollection.ACTIVITY_RECOMMENDATIONS_LIMITS.collectionName).addTimestamp()
        }
    }

    private suspend fun CollectionReference.addTimestamp() {
        this.add(mapOf("timestamp" to FieldValue.serverTimestamp())).await()
    }
}
