package com.weathersync.utils.ai

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** Interpret the request without weather, start IDs or alternative clock times. */
internal class CalendarQuery(
    today: LocalDate,
    forecastDates: Set<LocalDate>,
    request: String,
    private val inferDuration: Boolean
) {
    private fun weekday(day: DayOfWeek) = day.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
    private fun dayKey(date: LocalDate) = "${weekday(date.dayOfWeek)}_$date"

    // The local date of the request can precede the first forecast interval.
    private val dates = forecastDates.associateBy(::dayKey)
    // Let the decoder name an absent weekday without forcing it to pick a nearby date.
    private val absentWeekdays = DayOfWeek.values().filter { day ->
        forecastDates.none { it.dayOfWeek == day }
    }.map(::weekday)
    val instructions = "Check only the user's request for an explicit start day. " +
        "An activity alone (e.g. swimming), a duration, time or weather condition does not specify a day. Answer No. " +
        "For a weekday, date or relative day like today or tomorrow, answer Yes_ followed by the matching calendar key. " +
        "For a missing weekday give its English name. For other dates outside the calendar give OUTSIDE." +
        if (inferDuration) " Only for a calendar key append /unspecified unless the user states a duration. " +
            "Use /one_hour for one hour or /multiple_hours for longer. A date is not a duration." else ""
    val prompt = "Today is ${dayKey(today)}. Calendar: ${dates.keys.joinToString(" ")}\n" +
        "Request: $request\nDoes the request explicitly specify a particular day or date?"
    private val suffix = if (inferDuration) "/(unspecified|one_hour|multiple_hours)" else ""
    private val listed = dates.keys.joinToString("|", "(", ")") + suffix
    val pattern = "(No|Yes_${(absentWeekdays + "OUTSIDE" + listed).joinToString("|", "(", ")")})"
    val outputTokens = 32

    // Preserve the planner's ANY / OUTSIDE / calendar-key protocol in traces and replays.
    fun decode(raw: String): String {
        val answer = raw.trim()
        if (!Regex(pattern).matches(answer)) return ""
        if (answer == "No") return "ANY"
        val key = answer.removePrefix("Yes_")
        return if (key in absentWeekdays) "OUTSIDE" else key
    }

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
