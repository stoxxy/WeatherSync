package com.weathersync.features.activityPlanning.presentation

import com.weathersync.features.activityPlanning.domain.PlanConstraints
import kotlinx.serialization.Serializable
import java.time.LocalDateTime

/** Blank fields leave interpretation to the model. The two pickers store ISO local times. */
@Serializable
data class PlanConstraintInput(
    val duration: String = "",
    val wind: String = "",
    val feelsAbove: String = "",
    val from: String? = null,
    val until: String? = null
) {
    private val hours get() = duration.trim().toIntOrNull()
    private fun decimal(value: String): Double? {
        val number = value.trim().replace(',', '.').replace('−', '-')
        if (number.removePrefix("-").any { !it.isDigit() && it != '.' }) return null
        return number.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    fun durationValid(days: Int) = duration.isBlank() ||
        (duration.trim().all(Char::isDigit) && (hours ?: 0) in 1..days * 24)
    fun windValid() = wind.isBlank() || (decimal(wind) ?: 0.0) > 0
    fun temperatureValid() = feelsAbove.isBlank() || decimal(feelsAbove) != null

    fun rangeValid(): Boolean = runCatching {
        val start = from?.let { LocalDateTime.parse(it) }
        val end = until?.let { LocalDateTime.parse(it) }
        start == null || end == null || start.plusHours((hours ?: 1).toLong()) <= end
    }.getOrDefault(false)

    fun parse(days: Int): PlanConstraints? {
        if (!durationValid(days) || !windValid() || !temperatureValid() || !rangeValid()) return null
        return PlanConstraints(hours, decimal(wind), decimal(feelsAbove),
            from?.let { LocalDateTime.parse(it) }, until?.let { LocalDateTime.parse(it) })
    }
}
