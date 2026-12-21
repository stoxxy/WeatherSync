package com.weathersync.utils.ai

import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.MonthDay
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** Interpret the request without weather, start IDs or alternative clock times. */
internal class CalendarQuery(
    private val today: LocalDate,
    forecastDates: Set<LocalDate>,
    request: String,
    private val inferDuration: Boolean
) {
    private fun weekday(day: DayOfWeek) = day.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
    private fun dayKey(date: LocalDate) = "${weekday(date.dayOfWeek)}_$date"

    // Coverage is a constraint on the result, never a hint about the user's intent.
    private val dates = forecastDates.associateBy(::dayKey)
    private val weekdays = DayOfWeek.values().associateBy(::weekday)
    val instructions = "Extract the start day from the user's text in any language. " +
        "If the text contains no day, return None. A clock time, time of day, duration or weather alone is not a day. " +
        "Translate the stated day to Today, Tomorrow, DayAfterTomorrow, Yesterday, In_N_days, " +
        "an English weekday or Next_weekday for a strictly future occurrence. " +
        "Use YYYY-MM-DD or MM-DD for a calendar date. Do not invent a year or calculate dates." +
        if (inferDuration) {
            " If a day is present, also extract the activity length. Append /multiple_hours for more than " +
                "one hour, /one_hour for exactly one hour, or /unspecified only if no duration is given."
        } else ""
    val prompt = "Activity: $request\n" + if (inferDuration) "Start day and duration:" else "Start day:"
    private val suffix = if (inferDuration) "/(unspecified|one_hour|multiple_hours)" else ""
    private val weekdayNames = weekdays.keys.joinToString("|", "(", ")")
    private val twoDigits = "[0-9][0-9]"
    private val dayPattern = "(Today|Tomorrow|DayAfterTomorrow|Yesterday|In_([0-9]|$twoDigits)_days|" +
        "$weekdayNames|Next_$weekdayNames|$twoDigits-$twoDigits|$twoDigits$twoDigits-$twoDigits-$twoDigits)"
    val pattern = "(None|$dayPattern$suffix)"
    val outputTokens = 32

    // Resolve against local request time, even if the first observed interval is tomorrow.
    private fun resolve(day: String): LocalDate = when {
        day == "Today" -> today
        day == "Tomorrow" -> today.plusDays(1)
        day == "DayAfterTomorrow" -> today.plusDays(2)
        day == "Yesterday" -> today.minusDays(1)
        day.startsWith("In_") -> today.plusDays(day.substringAfter('_').substringBefore('_').toLong())
        day.startsWith("Next_") -> today.with(TemporalAdjusters.next(weekdays.getValue(day.removePrefix("Next_"))))
        day in weekdays -> today.with(TemporalAdjusters.nextOrSame(weekdays.getValue(day)))
        day.length == 5 -> {
            val md = MonthDay.parse("--$day")
            var year = today.year + if (md < MonthDay.from(today)) 1 else 0
            // MonthDay.atYear alone would silently turn 29 February into 28 February.
            while (!md.isValidYear(year)) year++
            md.atYear(year)
        }
        else -> LocalDate.parse(day)
    }

    // Preserve the planner's ANY / OUTSIDE / calendar-key protocol in traces and replays.
    fun decode(raw: String): String {
        val answer = raw.trim()
        if (!Regex(pattern).matches(answer)) return ""
        if (answer == "None") return "ANY"
        val day = answer.substringBefore('/')
        val key = try {
            dayKey(resolve(day))
        } catch (_: DateTimeException) {
            return ""
        }
        return if (key in dates) key + answer.removePrefix(day) else "OUTSIDE"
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
