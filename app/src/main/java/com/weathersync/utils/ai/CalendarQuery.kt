package com.weathersync.utils.ai

import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** Interpret the request without weather, start IDs or alternative clock times.
 * The next seven days plus today cover both ends of a rolling weekly forecast. */
internal class CalendarQuery(today: LocalDate, request: String, private val inferDuration: Boolean) {
    private val dates = (0L..7L).map { today.plusDays(it) }.associateBy { date ->
        val weekday = date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        "${weekday}_$date"
    }
    val instructions = "Extract the required start day from the request. " +
        "Default to ANY unless the user explicitly specifies one calendar day. " +
        "Never assume today. Weather, duration and time of day alone always mean ANY. " +
        "For a weekday or date return its calendar key. Return OUTSIDE for dates outside the calendar." +
        if (inferDuration) " Only for a calendar key append /unspecified unless the user states a duration. " +
            "Use /one_hour for one hour or /multiple_hours for longer. A date is not a duration." else ""
    val prompt = "Today is ${dates.keys.first()}. Calendar: ${dates.keys.joinToString(" ")}\n" +
        "Request: $request\nRequired day:"
    private val suffix = if (inferDuration) "/(unspecified|one_hour|multiple_hours)" else ""
    val pattern = "(ANY|OUTSIDE|${dates.keys.joinToString("|", "(", ")")}$suffix)"
    val outputTokens = 32

    // Only an explicit ANY can leave the set unrestricted.
    fun startDate(raw: String): LocalDate? {
        val key = raw.trim()
        if (key == "ANY") return null
        if (key == "OUTSIDE") throw NoForecastWindow()
        val date = dates[key.substringBefore('/')] ?: throw NoModelSuggestion()
        if (inferDuration) {
            when (key.substringAfter('/', "")) {
                "unspecified", "one_hour" -> Unit
                "multiple_hours" -> throw ConfirmPlanDuration()
                else -> throw NoModelSuggestion()
            }
        } else if ('/' in key) throw NoModelSuggestion()
        return date
    }
}
