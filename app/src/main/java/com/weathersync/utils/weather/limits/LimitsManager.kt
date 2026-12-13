package com.weathersync.utils.weather.limits

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.CollectionReference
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
import java.util.UUID
import java.util.concurrent.TimeUnit

sealed class GenerationType(
    val regularLimitManagerConfig: LimitManagerConfig,
    val premiumLimitManagerConfig: LimitManagerConfig
) {
    // One window of recent events for enforcement and one extra window for expiry cleanup.
    internal val historySize: Long
        get() = 2L * maxOf(regularLimitManagerConfig.count, premiumLimitManagerConfig.count)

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
    private val auth: FirebaseAuth,
    private val firestore: FirebaseFirestore,
    private val currentWeatherDAO: HomeCache,
    private val weatherUpdater: WeatherUpdater,
    private val timeAPI: TimeAPI
) {
    private val account = auth.currentUser?.uid

    private fun requireAccount(): String {
        check(account != null && auth.currentUser?.uid == account) { "Session changed" }
        return account
    }

    private fun events(type: GenerationType): CollectionReference {
        val collection = when (type) {
            is GenerationType.CurrentWeather -> FirestoreLimitCollection.CURRENT_WEATHER_LIMITS
            GenerationType.ActivityRecommendations -> FirestoreLimitCollection.ACTIVITY_RECOMMENDATIONS_LIMITS
        }
        return firestore.collection(requireAccount()).document("limits").collection(collection.collectionName)
    }

    suspend fun calculateLimit(
        isSubscribed: IsSubscribed,
        generationType: GenerationType
    ): Limit {
        requireAccount()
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
        val config = if (isSubscribed) generationType.premiumLimitManagerConfig
            else generationType.regularLimitManagerConfig
        val windowMillis = TimeUnit.HOURS.toMillis(config.durationInHours.toLong())
        val cutoff = timeAPI.getRealDateTime().time - windowMillis
        val snapshot = events(generationType)
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .limit(generationType.historySize)
            .get(Source.SERVER).await()
        requireAccount()

        // With N allowed uses, the Nth newest event must expire to open a slot.
        // This also handles a downgrade while more than N events are still active.
        val documents = snapshot.documents
        val times = documents.map { doc ->
            checkNotNull(doc.getTimestamp("timestamp")) { "Missing usage timestamp" }.toDate().time
        }
        val release = times.getOrNull(config.count - 1)?.takeIf { it > cutoff }
        val expired = documents.drop(times.count { it > cutoff })
        if (expired.isNotEmpty()) {
            val batch = firestore.batch()
            expired.forEach { batch.delete(it.reference) }
            batch.commit().await()
        }
        requireAccount()
        return Limit(isReached = release != null, nextUpdateDateTime = release?.let { Date(it + windowMillis) })
    }

    suspend fun recordTimestamp(generationType: GenerationType.CurrentWeather) {
        events(generationType).add(mapOf("timestamp" to FieldValue.serverTimestamp())).await()
    }

    /** Reusing the same request ID never creates a second event or moves its expiry. */
    suspend fun recordPlan(requestId: UUID) {
        val event = events(GenerationType.ActivityRecommendations).document(requestId.toString())
        firestore.runTransaction { transaction ->
            requireAccount()
            if (!transaction.get(event).exists()) {
                transaction.set(event, mapOf("timestamp" to FieldValue.serverTimestamp()))
            }
            Unit
        }.await()
    }
}
