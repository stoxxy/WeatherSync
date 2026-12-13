package com.weathersync.features.activityPlanning.data

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/** Inclusive UTC sample bounds. N one-hour intervals need N + 1 measurements. */
data class ForecastDates(
    val startDate: String,
    val endDate: String,
    val days: Int
) {
    companion object {
        fun upcoming(days: Int, now: Instant = Instant.now()): ForecastDates {
            val hour = now.truncatedTo(ChronoUnit.HOURS)
            val next = if (hour == now) hour else hour.plus(1, ChronoUnit.HOURS)
            val start = LocalDateTime.ofInstant(next, ZoneOffset.UTC)
            return ForecastDates(start.toString(), start.plusDays(days.toLong()).toString(), days)
        }
    }
}
