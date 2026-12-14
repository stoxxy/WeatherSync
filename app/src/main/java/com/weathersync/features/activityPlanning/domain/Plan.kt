package com.weathersync.features.activityPlanning.domain

import java.time.LocalDateTime

/** The earliest included start, independent of display order, locale and 12/24-hour formatting. */
data class PlanAnswer(
    val text: String,
    val firstStart: LocalDateTime,
    // Source row IDs in model order, including selections displayed after the earliest one.
    val selectedIds: List<Int> = emptyList()
)

/** Explicit form limits apply independently of any start day identified by the model.
 * Times are local to the forecast. An activity may end exactly at finishBy. */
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
