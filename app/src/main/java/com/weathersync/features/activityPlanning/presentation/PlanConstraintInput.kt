package com.weathersync.features.activityPlanning.presentation

import com.weathersync.features.activityPlanning.domain.PlanConstraints

/** Empty fields leave the corresponding decision to the user's free-form request. */
data class PlanConstraintInput(
    val duration: String = "",
    val wind: String = ""
) {
    private val hours get() = duration.trim().toIntOrNull()
    private val speed get() = wind.trim().replace(',', '.').toDoubleOrNull()

    fun durationValid(days: Int) = duration.isBlank() ||
        (duration.trim().all(Char::isDigit) && (hours ?: 0) in 1..days * 24)

    fun windValid() = wind.isBlank() ||
        (wind.trim().all { it.isDigit() || it == '.' || it == ',' } &&
            speed?.let { it.isFinite() && it > 0 } == true)

    fun parse(days: Int): PlanConstraints? =
        if (durationValid(days) && windValid()) PlanConstraints(hours, speed) else null
}
