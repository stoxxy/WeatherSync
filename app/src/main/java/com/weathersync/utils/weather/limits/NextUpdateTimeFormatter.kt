package com.weathersync.utils.weather.limits

import java.text.DateFormat
import java.text.SimpleDateFormat
import java.time.Clock
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class NextUpdateTimeFormatter(
    private val clock: Clock,
    private val locale: Locale
) {
    fun format(date: Date): String {
        val zone = TimeZone.getTimeZone(clock.zone)
        val today = LocalDate.now(clock)
        val next = date.toInstant().atZone(clock.zone).toLocalDate()
        val time = DateFormat.getTimeInstance(DateFormat.SHORT, locale)
            .apply { timeZone = zone }.format(date)
        if (today == next) return time
        val pattern = if (today.year == next.year) "dd MMM" else "dd MMM yyyy"
        val day = SimpleDateFormat(pattern, locale).apply { timeZone = zone }.format(date)
        return "$time, $day"
    }
}
