package com.weathersync.utils.ai

import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** Date interpretation is independent of the weather. Include the whole local week
 * even for a shorter forecast, so an unavailable weekday can be named and rejected.
 * A rolling 168-hour forecast can cover parts of two dates with the same weekday. */
internal class CalendarQuery(today: LocalDate, request: String) {
    private val dates = (0L..7L).map { today.plusDays(it) }.associateBy { date ->
        val weekday = date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        "${weekday}_$date"
    }
    val instructions = "Extract the required start day from the request. " +
        "Return ANY if no single day is specified. A duration or time of day alone means ANY. " +
        "For a weekday or date return its calendar key. Return OUTSIDE for dates outside the calendar."
    val prompt = "Today is ${dates.keys.first()}. Calendar: ${dates.keys.joinToString(" ")}\n" +
        "Request: $request\nRequired day:"
    val pattern = dates.keys.joinToString("|", "(ANY|OUTSIDE|", ")")
    val outputTokens = 24

    // Only an explicit ANY can leave the set unrestricted.
    fun startDate(raw: String): LocalDate? = when (val key = raw.trim()) {
        "ANY" -> null
        "OUTSIDE" -> throw NoForecastWindow()
        else -> dates[key] ?: throw NoModelSuggestion()
    }
}
