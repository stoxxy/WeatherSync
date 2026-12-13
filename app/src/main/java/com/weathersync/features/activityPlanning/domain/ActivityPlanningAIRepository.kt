package com.weathersync.features.activityPlanning.domain

import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.utils.subscription.IsSubscribed
import java.time.LocalDateTime

/** The earliest included start, independent of display order, locale and 12/24-hour formatting. */
data class PlanAnswer(val text: String, val firstStart: LocalDateTime)

/** Numeric limits explicitly supplied by the user. Both fields are optional. */
data class PlanConstraints(val durationHours: Int? = null, val windBelowKmh: Double? = null) {
    init {
        require(durationHours == null || durationHours in 1..168)
        require(windBelowKmh == null || (windBelowKmh.isFinite() && windBelowKmh > 0))
    }
}

class ActivityPlanningAIRepository(
    private val generate: suspend (String, IsSubscribed, Forecast, PlanConstraints) -> PlanAnswer
) {
    suspend fun generateRecommendations(
        activity: String, isSubscribed: IsSubscribed, forecast: Forecast,
        constraints: PlanConstraints = PlanConstraints()
    ): PlanAnswer = generate(activity, isSubscribed, forecast, constraints)
}
