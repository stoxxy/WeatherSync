package com.weathersync.features.home.domain

import java.time.Clock
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalQueries

class WeatherUpdater(
    private val clock: Clock,
    val minutes: Int
) {
    fun isLocalWeatherFresh(time: String): Boolean {
        val observed = runCatching {
            val parsed = DateTimeFormatter.ISO_DATE_TIME.parse(time)
            val local = LocalDateTime.from(parsed)
            // Legacy observations can have only a local clock reading. A missing or
            // repeated hour during a clock change cannot identify one observation.
            val offset = parsed.query(TemporalQueries.offset())
                ?: clock.zone.rules.getValidOffsets(local).singleOrNull() ?: return false
            local.toInstant(offset)
        }.getOrNull() ?: return false
        val age = Duration.between(observed, clock.instant())
        return !age.isNegative && age.toMinutes() < minutes
    }
}
