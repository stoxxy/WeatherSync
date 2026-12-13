package com.weathersync.utils.ai

import com.weathersync.features.activityPlanning.data.SingleForecast
import java.time.LocalDateTime
import java.util.Locale

// Only apply ordinary walking preferences to an unambiguous request. For example, a
// photographer looking for a snowy walk still needs the general-purpose selector.
private enum class WalkLanguage(pattern: String) {
    EN("""(?:walking|(?:go for )?(?:a )?(?:walk|stroll))"""),
    PL("""(?:spacer|spacerowanie|pójść na spacer|iść na spacer)"""),
    RU("""(?:прогулка|гулять|погулять|прогуляться|пойти на прогулку)""");

    val activity = Regex(pattern)
}

private val walkTime = Regex(
    """(?<![\p{L}\d])(?:(today|tomorrow|dziś|dzisiaj|jutro|сегодня|завтра|\d{4}-\d{2}-\d{2})|""" +
        """(morning|afternoon|evening|rano|wieczorem|po południu|утром|днём|вечером|""" +
        """(?:at|before|after|o|po|przed|в|до|после) (?:[01]?\d|2[0-3]):[0-5]\d(?: [ap]m)?|""" +
        """(?:at|before|after) (?:[1-9]|1[0-2]) ?[ap]m)|""" +
        """((?:for |przez |на )?\d{1,3}[ -](?:hours?|hrs?|godzin(?:y|ę)?|час(?:а|ов)?)))(?![\p{L}\d])"""
)

private data class WalkRequest(val language: WalkLanguage, val flexibleHours: Boolean)

private fun walkRequest(activity: String): WalkRequest? {
    val request = activity.lowercase(Locale.ROOT).trim().trimEnd('.', '?', '!')
    val base = walkTime.replace(request, " ").trim().replace(Regex("""\s+"""), " ")
    val language = WalkLanguage.entries.firstOrNull { it.activity.matches(base) } ?: return null
    val constraints = walkTime.findAll(request).toList()
    // Leave compound requests to the general selector, just like requestedHours.
    if ((1..3).any { group -> constraints.count { it.groups[group] != null } > 1 }) return null
    return WalkRequest(language, flexibleHours = constraints.none { it.groups[2] != null })
}

// These are preferences for an ordinary walk, not safety or medical thresholds.
// Compare the worst conditions over the whole requested duration, in common units.
private data class WalkConditions(
    val low: Double, val high: Double, val wind: Double, val precipitation: Double,
    val visibility: Double, val wet: Boolean
) {
    val discomfort = maxOf(12 - low, high - 22, 0.0)

    fun dominates(other: WalkConditions): Boolean {
        val noWorse = (!wet || other.wet) && precipitation <= other.precipitation &&
            discomfort <= other.discomfort && wind <= other.wind && visibility >= other.visibility
        return noWorse && (wet != other.wet || precipitation < other.precipitation ||
            discomfort < other.discomfort || wind < other.wind || visibility > other.visibility)
    }
}

private fun conditions(window: List<SingleForecast>): WalkConditions? {
    val weather = window.map { it.adviceWeather() ?: return null }
    if (weather.any { it.severe }) return null
    return WalkConditions(
        weather.minOf { it.celsius }, weather.maxOf { it.celsius }, weather.maxOf { it.windKmh },
        window.maxOf { (it.precipProb.value as Number).toDouble() },
        window.minOf { it.visibilityMetres()?.coerceAtMost(10_000.0) ?: return null },
        weather.any { it.wet }
    )
}

internal class WalkingForecast private constructor(
    private val language: WalkLanguage,
    val candidates: List<Int>
) {
    companion object {
        fun create(
            activity: String, starts: List<Int>, times: List<LocalDateTime>,
            rows: List<SingleForecast>, duration: Int
        ): WalkingForecast? {
            val (language, flexibleHours) = walkRequest(activity) ?: return null
            val windows = starts.mapNotNull { id ->
                val window = rows.subList(id, id + duration)
                if (window.any { !it.usable() }) return@mapNotNull null
                conditions(window)?.let { id to it }
            }.toMap()
            // The upstream time filter takes precedence over default waking hours.
            val preferred = windows.keys.filter { !flexibleHours || times[it].hour in 7..20 }
                .ifEmpty { windows.keys.toList() }
            val candidates = preferred.filter { id ->
                preferred.none { other -> windows.getValue(other).dominates(windows.getValue(id)) }
            }
            return WalkingForecast(language, candidates)
        }
    }

    fun unavailable(noRecords: Boolean): String = when (language) {
        WalkLanguage.EN -> if (noRecords) "The forecast does not cover the requested walking time."
            else "No suitable time for a walk was found in the available forecast."
        WalkLanguage.PL -> if (noRecords) "Prognoza nie obejmuje wskazanego czasu spaceru."
            else "W dostępnej prognozie nie znaleziono odpowiedniego czasu na spacer."
        WalkLanguage.RU -> if (noRecords) "На указанное время прогулки нет прогноза."
            else "В доступном прогнозе не нашлось подходящего времени для прогулки."
    }
}
