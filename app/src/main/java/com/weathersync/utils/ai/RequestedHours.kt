package com.weathersync.utils.ai

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale

/** Recognize simple, unambiguous date/time requests. Leave compound requests to the model. */
internal fun requestedHours(activity: String, now: LocalDateTime, hours: List<LocalDateTime>): List<Int> {
    val future = hours.indices.filter { hours[it] >= now }
    val text = activity.lowercase(Locale.ROOT)
    if (Regex("""\b(or|albo|lub|или|not|except|nie|oprócz|не|кроме|from|od|от|starting|between|między|между|until|do|до|am|pm)\b""").containsMatchIn(text)) return future
    val dateHints = Regex("""\b(today|dzisiaj|dziś|сегодня|tomorrow|jutro|завтра|\d{4}-\d{2}-\d{2})\b""")
        .findAll(text).toList()
    val times = Regex("""\b(after|po|после|before|przed|перед)\s+([01]?\d|2[0-3]):([0-5]\d)\b""")
        .findAll(text).toList()
    if (dateHints.size > 1 || times.size > 1 || "day after tomorrow" in text) return future
    val date = when (val hint = dateHints.singleOrNull()?.value) {
        null -> null
        "today", "dzisiaj", "dziś", "сегодня" -> now.toLocalDate()
        "tomorrow", "jutro", "завтра" -> now.toLocalDate().plusDays(1)
        else -> runCatching { LocalDate.parse(hint) }.getOrNull()
    }
    val limit = times.singleOrNull()
    val clock = limit?.let { LocalTime.of(it.groupValues[2].toInt(), it.groupValues[3].toInt()) }
    return future.filter { index ->
        val hour = hours[index]
        (date == null || hour.toLocalDate() == date) && (clock == null ||
            if (limit?.groupValues?.get(1) in listOf("before", "przed", "перед")) hour.toLocalTime() < clock
            else hour.toLocalTime() > clock)
    }
}
