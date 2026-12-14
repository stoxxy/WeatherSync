package com.weathersync.utils.ai

import com.weathersync.features.activityPlanning.data.SingleForecast
import com.weathersync.utils.weather.weatherCodeToDescription
import java.util.Locale

private val explanationWords = Regex("\\p{L}[\\p{L}\\p{M}'’\\-]*")
private val explanationSeparators = Regex("[^\\p{L}\\p{N}]+")
private val forecastLabels = (0..99).map { normalizedExplanation(weatherCodeToDescription(it)) }.toSet()
private val explanationInstructions = setOf(
    "short qualitative reason in the request language",
    "short qualitative reason",
    "short explanation in the request language"
)

internal fun normalizedExplanation(text: String): String =
    explanationSeparators.replace(text.lowercase(Locale.ROOT), " ").trim()

// This rejects incomplete output and metadata echoes. The model still has to explain
// the relationship between the supplied weather and the activity in its instructions.
internal fun isCompletePlannerExplanation(reason: String, activity: String): Boolean {
    val sentence = reason.trim().trimEnd('"', '\'', '”', '»')
    if ('\n' in sentence || '_' in sentence || sentence.any(Char::isDigit)) return false
    if (sentence.lastOrNull() !in setOf('.', '!', '?', '。', '！', '？', '؟', '।')) return false
    val normalized = normalizedExplanation(sentence)
    if (normalized == normalizedExplanation(activity) || normalized in forecastLabels ||
        normalized in explanationInstructions) return false
    return explanationWords.findAll(sentence).count() >= 4 || sentence.count { Character.getType(it) == Character.OTHER_LETTER.toInt() } >= 8
}

internal fun SingleForecast.visibilityMetres(): Double? {
    val scale = when (visibility.unit) {
        "m" -> 1.0
        "km" -> 1_000.0
        "mi" -> 1_609.344
        else -> return null
    }
    return (visibility.value as Number).toDouble() * scale
}
