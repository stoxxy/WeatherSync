package com.weathersync.utils.ai

import com.weathersync.utils.weather.weatherCodeToDescription
import java.util.Locale

private val explanationWords = Regex("\\p{L}[\\p{L}\\p{M}'’\\-]*")
private val explanationCjk = Regex("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}]")
private val explanationSeparators = Regex("[^\\p{L}\\p{N}]+")
private val forecastLabels = (0..99).map { normalizedExplanation(weatherCodeToDescription(it)) }.toSet()
private val explanationInstructions = setOf(
    "short qualitative reason in the request language",
    "short qualitative reason",
    "short explanation in the request language"
)

private fun normalizedExplanation(text: String): String =
    explanationSeparators.replace(text.lowercase(Locale.ROOT), " ").trim()

// This rejects incomplete output and metadata echoes. The model still has to explain
// the relationship between the supplied weather and the activity in its instructions.
internal fun isCompletePlannerExplanation(reason: String, activity: String): Boolean {
    val sentence = reason.trim().trimEnd('"', '\'', '”', '»')
    if (sentence.lastOrNull() !in setOf('.', '!', '?', '。', '！', '？')) return false
    val normalized = normalizedExplanation(sentence)
    if (normalized == normalizedExplanation(activity) || normalized in forecastLabels ||
        normalized in explanationInstructions) return false
    return explanationWords.findAll(sentence).count() >= 4 || explanationCjk.findAll(sentence).count() >= 12
}

internal suspend fun validatePlannerExplanations(
    reply: String,
    allowed: List<Int>,
    activity: String,
    repair: suspend (List<ExplainedHour>) -> String
): List<ExplainedHour> {
    val selected = parseExplainedHours(reply, allowed)
    val incomplete = selected.filterNot { isCompletePlannerExplanation(it.reason, activity) }
    if (incomplete.isEmpty()) return selected

    val expectedIds = incomplete.map { it.id }
    val corrected = parseExplainedHours(repair(incomplete), expectedIds)
    require(corrected.map { it.id }.toSet() == expectedIds.toSet() &&
        corrected.all { isCompletePlannerExplanation(it.reason, activity) }) {
        "Incomplete planner explanations after repair"
    }
    val byId = corrected.associateBy { it.id }
    return selected.map { byId[it.id] ?: it }
}
