package com.weathersync.features.activityPlanning.domain

import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.utils.subscription.IsSubscribed

/** Numeric limits explicitly supplied by the user. Both fields are optional. */
data class PlanConstraints(val durationHours: Int? = null, val windBelowKmh: Double? = null) {
    init {
        require(durationHours == null || durationHours in 1..168)
        require(windBelowKmh == null || (windBelowKmh.isFinite() && windBelowKmh > 0))
    }
}

class ActivityPlanningAIRepository(
    private val generate: suspend (String, IsSubscribed, Forecast, PlanConstraints) -> String
) {
    suspend fun generateRecommendations(
        activity: String, isSubscribed: IsSubscribed, forecast: Forecast,
        constraints: PlanConstraints = PlanConstraints()
    ): String = generate(activity, isSubscribed, forecast, constraints)
}
