package com.weathersync.features.home.domain

import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.settings.data.WeatherUnit
import com.weathersync.utils.weather.weatherCodeToDescription
import java.util.Locale
import kotlin.math.roundToInt

internal const val HOME_ADVICE_VERSION = "home-advice-2"

internal class HomeAdviceContract(private val language: String) {
    private val cautionPrefix = when (language) {
        "en" -> "Avoid "
        "pl" -> "Unikaj "
        "ru" -> "Избегай "
        else -> ""
    }
    private val sentence = """^[^\r\n]+[.!?。！？؟।]$"""
    private val caution = """^${cautionPrefix}[^\r\n]+[.!?。！？؟।]$"""

    val instructions = buildString {
        append("Write a single JSON object in $language. Use exactly two strings in each array. ")
        append("recommendedActivities: a practical outing and a different everyday activity. ")
        append("unrecommendedActivities: two plans to avoid and why. ")
        if (cautionPrefix.isNotEmpty()) append("Start both warnings with \"${cautionPrefix.trim()}\" followed by the activity. ")
        append("whatToBring: one garment and one other useful item. ")
        append("Each string is one short, complete sentence with an action and a reason grounded in the supplied weather. ")
        append("Use plain text without numbering or Markdown. Do not invent named places, facilities, ice, gusts or later weather.")
    }

    fun schema(): Map<String, Any> {
        // LiteRT enforces the container shape. Forced text inside a string can conflict with Gemma tokens.
        val entries = mapOf("type" to "array", "minItems" to 2, "maxItems" to 2,
            "items" to mapOf("type" to "string"))
        val properties = mapOf(
            "recommendedActivities" to entries,
            "unrecommendedActivities" to entries,
            "whatToBring" to entries
        )
        return mapOf("type" to "object", "properties" to properties,
            "required" to properties.keys.toList(), "additionalProperties" to false)
    }

    fun validate(advice: Suggestions) {
        val sections = listOf(advice.recommendedActivities, advice.unrecommendedActivities, advice.whatToBring)
        val items = sections.flatten()
        val complete = Regex(sentence)
        val warning = Regex(caution)
        if (sections.any { it.size != 2 } || items.any { !it.trim().matches(complete) } ||
            advice.unrecommendedActivities.any { !it.trim().matches(warning) }) {
            throw InvalidHomeAdvice(AdviceProblem.INCOMPLETE)
        }
        fun normalize(text: String) = text.trim().removePrefix(cautionPrefix).trimEnd('.', '!', '?', '。', '！', '？', '؟', '।')
            .trim().lowercase(Locale.ROOT)
        if (items.map(::normalize).distinct().size != items.size) throw InvalidHomeAdvice(AdviceProblem.CONFLICT)
    }
}

internal fun homeWeatherFacts(weather: CurrentWeather): String {
    val celsius = WeatherUnit.Temperature.Celsius.unitName
    val knownTemp = weather.tempUnit == celsius || weather.tempUnit == WeatherUnit.Temperature.Fahrenheit.unitName
    val temperature = if (knownTemp && weather.temp.isFinite()) {
        val degrees = convertTemperature(weather.temp, weather.tempUnit, celsius)
        String.format(Locale.ROOT, "%.1f °C", degrees)
    } else "${weather.temp} ${weather.tempUnit}"
    val unit = canonicalWindUnit(weather.windSpeedUnit)
    val kmh = WeatherUnit.WindSpeed.KMH.unitName
    val knownWind = unit in setOf(kmh, WeatherUnit.WindSpeed.MS.unitName, WeatherUnit.WindSpeed.MPH.unitName)
    val wind = if (knownWind && weather.windSpeed.isFinite() && weather.windSpeed >= 0) {
        val speed = convertWindSpeed(weather.windSpeed, unit, kmh)
        String.format(Locale.ROOT, "%.1f km/h (%s)", speed, beaufortDescription(speed.roundToInt()))
    } else "${weather.windSpeed} ${weather.windSpeedUnit}"
    return listOfNotNull("Place: ${weather.locality}", weather.time?.let { "Local time: $it" },
        "Air: $temperature", "Wind: $wind", "Reported conditions: ${weatherCodeToDescription(weather.weatherCode)}")
        .joinToString("\n")
}

// Beaufort scale, rounded whole km/h (Environment and Climate Change Canada).
private fun beaufortDescription(kmh: Int) = when (kmh) {
    0 -> "calm"
    in 1..5 -> "light air"
    in 6..11 -> "light breeze"
    in 12..19 -> "gentle breeze"
    in 20..28 -> "moderate breeze"
    in 29..38 -> "fresh breeze"
    in 39..49 -> "strong breeze"
    in 50..61 -> "near gale"
    in 62..74 -> "gale"
    in 75..88 -> "strong gale"
    in 89..102 -> "storm"
    in 103..117 -> "violent storm"
    else -> "hurricane-force wind"
}
