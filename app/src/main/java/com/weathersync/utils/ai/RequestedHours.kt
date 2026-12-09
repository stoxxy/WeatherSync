package com.weathersync.utils.ai

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale

/** Recognize simple, unambiguous date/time requests. Leave compound requests to the model. */
internal fun requestedHours(activity: String, now: LocalDateTime, hours: List<LocalDateTime>): List<Int> {
    val future = hours.indices.filter { hours[it] >= now }
    val text = activity.lowercase(Locale.ROOT)
    if (Regex("""(?<![\p{L}\d])(or|albo|lub|или|not|except|nie|oprócz|не|кроме|starting)(?![\p{L}\d])""").containsMatchIn(text)) return future
    val dateHints = Regex("""(?<![\p{L}\d])(day after tomorrow|pojutrze|послезавтра|today|dzisiaj|dziś|сегодня|tomorrow|jutro|завтра|\d{4}-\d{2}-\d{2})(?![\p{L}\d])""")
        .findAll(text).toList()
    if (dateHints.size > 1) return future
    val date = when (val hint = dateHints.singleOrNull()?.value) {
        null -> null
        "today", "dzisiaj", "dziś", "сегодня" -> now.toLocalDate()
        "tomorrow", "jutro", "завтра" -> now.toLocalDate().plusDays(1)
        "day after tomorrow", "pojutrze", "послезавтра" -> now.toLocalDate().plusDays(2)
        else -> runCatching { LocalDate.parse(hint) }.getOrNull() ?: return emptyList()
    }
    val prefix = dateHints.singleOrNull()?.let { text.take(it.range.first).trimEnd().substringAfterLast(' ') }
    // A weekday with a relative operator is a range rather than an exact day.
    if (Regex("""(?:before|after|until|from|przed|od|do|po|после|до)\s+(?:${weekdays.joinToString("|") { it.pattern }})""").containsMatchIn(text)) return future
    val weekday = weekdays.indexOfFirst { it.containsMatchIn(text) }
    val distinctWeekdays = weekdays.count { it.containsMatchIn(text) }
    val period = dayParts.filter { it.first.containsMatchIn(text) }.singleOrNull()?.second
    val scoped = future.filter { index ->
        val day = hours[index].toLocalDate()
        if (distinctWeekdays == 1 && day.dayOfWeek.value != weekday + 1) return@filter false
        if (period != null && hours[index].hour !in period) return@filter false
        date == null || when (prefix) {
            "from", "od", "от" -> day >= date
            "after", "po", "после" -> day > date
            "until", "do", "до" -> day <= date
            "before", "przed", "перед" -> day < date
            else -> day == date
        }
    }
    val times = Regex("""(?<![\p{L}\d])(after|po|после|before|przed|перед|at|o|в|from|od|until|do|до)\s+([01]?\d|2[0-3])(?::([0-5]\d)|(?=\s*(?:am|pm)))\s*(am|pm)?(?![\p{L}\d])""")
        .findAll(text).toList()
    // Night-spanning and multi-clause windows need context; leave the hourly rows for the model.
    if (times.size > 1) return scoped
    val limit = times.singleOrNull() ?: return scoped
    val hour = limit.groupValues[2].toInt()
    val marker = limit.groupValues[4]
    if (marker.isNotEmpty() && hour !in 1..12) return emptyList()
    val clock = LocalTime.of(when (marker) {
        "am" -> hour % 12
        "pm" -> hour % 12 + 12
        else -> hour
    }, limit.groupValues[3].ifEmpty { "0" }.toInt())
    return scoped.filter { index ->
        val time = hours[index].toLocalTime()
        when (limit.groupValues[1]) {
            "before", "przed", "перед" -> time < clock
            "after", "po", "после" -> time > clock
            "from", "od" -> time >= clock
            "until", "do", "до" -> time <= clock
            else -> time == clock
        }
    }
}

private fun words(alternatives: String) = Regex("""(?<![\p{L}\d])(?:$alternatives)(?![\p{L}\d])""")

private val weekdays = listOf(
    "monday|poniedziałek|понедельник", "tuesday|wtorek|вторник",
    "wednesday|środa|środę|среда|среду", "thursday|czwartek|четверг",
    "friday|piątek|пятница|пятницу", "saturday|sobota|sobotę|суббота|субботу",
    "sunday|niedziela|niedzielę|воскресенье"
).map(::words)

private val dayParts = listOf(
    words("morning|rano|ranka|утром") to 6..11,
    words("afternoon|po południu|днём") to 12..17,
    words("evening|wieczorem|вечером") to 18..22
)

internal fun durationHours(activity: String): Int {
    val durations = Regex("""(?i)(?<![\p{L}\d.,])(\d{1,3})[ -]*(?:hours?|hrs?|godzin(?:y|ę)?|час(?:а|ов)?)(?![\p{L}\d])""")
        .findAll(activity).toList()
    val match = durations.singleOrNull() ?: return 1
    val prefix = activity.take(match.range.first).trimEnd().lowercase(Locale.ROOT)
    if (Regex("""(?:^|\s)(?:in|after|within|za|po|через|спустя|за)$""").containsMatchIn(prefix)) return 1
    return match.groupValues[1].toInt().coerceAtLeast(1)
}
