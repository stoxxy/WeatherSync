package com.weathersync.features.home.domain

import java.time.Clock
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class WeatherUpdater(
    private val clock: Clock,
    val minutes: Int
) {
    fun isLocalWeatherFresh(time: String): Boolean {
        val formatter = DateTimeFormatter.ISO_DATE_TIME
        val currDate = LocalDateTime.now(clock)
        val formattedInputTime = runCatching { LocalDateTime.parse(time, formatter) }.getOrNull() ?: return false
        val duration = Duration.between(formattedInputTime, currDate)
        val isFresh = !duration.isNegative && duration.toMinutes() < minutes
        return isFresh
    }
}