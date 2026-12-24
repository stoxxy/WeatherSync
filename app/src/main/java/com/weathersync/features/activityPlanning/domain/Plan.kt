package com.weathersync.features.activityPlanning.domain

import java.time.LocalDateTime

data class PlanAnswer(
    val text: String,
    val firstStart: LocalDateTime,
    // IDs refer to rows in the original forecast.
    val selectedIds: List<Int> = emptyList()
)

/** Times are local to the forecast. An activity may end exactly at finishBy. */
data class PlanConstraints(
    val durationHours: Int? = null,
    val windBelowKmh: Double? = null,
    val feelsAboveC: Double? = null,
    val startFrom: LocalDateTime? = null,
    val finishBy: LocalDateTime? = null
) {
    init {
        require(durationHours == null || durationHours in 1..168)
        require(windBelowKmh == null || (windBelowKmh.isFinite() && windBelowKmh > 0))
        require(feelsAboveC == null || feelsAboveC.isFinite())
        require(startFrom == null || finishBy == null || startFrom.plusHours((durationHours ?: 1).toLong()) <= finishBy)
    }
}
