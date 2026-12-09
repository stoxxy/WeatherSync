package com.weathersync.features.activityPlanning.domain

import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.utils.subscription.IsSubscribed

class ActivityPlanningAIRepository(
    private val generate: suspend (String, IsSubscribed, Forecast) -> String
) {
    suspend fun generateRecommendations(activity: String, isSubscribed: IsSubscribed, forecast: Forecast): String =
        generate(activity, isSubscribed, forecast)
}
