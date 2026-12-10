package com.weathersync.features.home.domain

import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.settings.data.WeatherUnit
import com.weathersync.utils.weather.weatherCodeToDescription
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale
import kotlin.math.roundToInt

internal enum class AdviceProblem { JSON, INCOMPLETE, CONFLICT }

internal enum class HomeTip(val key: String, val role: String) {
    OUTING("outing", "a practical outing"),
    EVERYDAY("everyday", "a different everyday activity"),
    CAUTION_ONE("caution1", "one plan to avoid"),
    CAUTION_TWO("caution2", "a different plan to avoid"),
    WEAR("wear", "a garment to wear"),
    BRING("bring", "another item to carry")
}

internal data class HomeAdviceReview(
    val accepted: Map<HomeTip, String>,
    val issues: Map<HomeTip, String>
) {
    fun suggestions() = Suggestions(
        recommendedActivities = listOfNotNull(accepted[HomeTip.OUTING], accepted[HomeTip.EVERYDAY]),
        unrecommendedActivities = listOfNotNull(accepted[HomeTip.CAUTION_ONE], accepted[HomeTip.CAUTION_TWO]),
        whatToBring = listOfNotNull(accepted[HomeTip.WEAR], accepted[HomeTip.BRING])
    )

    fun describeIssues() = issues.entries.joinToString { (tip, issue) -> "${tip.key}=$issue" }

    fun requireComplete(): Suggestions {
        if (issues.isNotEmpty()) {
            val problem = if (issues.values.all { it == "duplicate" }) AdviceProblem.CONFLICT else AdviceProblem.INCOMPLETE
            throw InvalidHomeAdvice(problem, describeIssues(), suggestions())
        }
        return suggestions()
    }
}

internal class InvalidHomeAdvice(
    val problem: AdviceProblem,
    detail: String,
    val accepted: Suggestions = Suggestions()
) : IllegalArgumentException("${problem.name} ($detail)")

internal const val HOME_ADVICE_VERSION = "home-advice-2"

internal class HomeAdviceContract(private val language: String) {
    private val cautionOpenings = when (language) {
        "en" -> listOf("Avoid", "Skip", "Steer clear of", "Stay away from", "Do not", "Don't", "Don’t")
        "pl" -> listOf("Unikaj", "Zrezygnuj z", "Omiń")
        "ru" -> listOf("Избегай", "Воздержись от", "Откажись от")
        else -> emptyList()
    }
    private val punctuation = ".!?。！？؟।"

    val instructions = buildString {
        append("Write a single JSON object in $language. Use exactly two strings in each array. ")
        append("recommendedActivities: a practical outing and a different everyday activity. ")
        append("unrecommendedActivities: two plans to avoid and why. ")
        cautionOpenings.firstOrNull()?.let { append("Start both warnings with \"$it\" followed by the activity. ") }
        append("whatToBring: one garment and one other useful item. ")
        append("Each string is one short, complete sentence with an action, a reason grounded in the supplied weather and final punctuation. ")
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

    fun decode(raw: String): Suggestions {
        val obj = jsonObject(raw) ?: throw InvalidHomeAdvice(AdviceProblem.JSON, "expected a JSON object")
        fun section(name: String) = (obj[name] as? JsonArray).orEmpty().map { entry ->
            (entry as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        }
        return Suggestions(recommendedActivities = section("recommendedActivities"),
            unrecommendedActivities = section("unrecommendedActivities"), whatToBring = section("whatToBring"))
    }

    fun review(advice: Suggestions): HomeAdviceReview {
        val entries = mutableMapOf<HomeTip, String>()
        val issues = mutableMapOf<HomeTip, String>()
        fun section(values: List<String>, first: HomeTip, second: HomeTip) {
            for ((index, tip) in listOf(first, second).withIndex()) {
                if (values.size > 2 || index >= values.size) issues[tip] = "count_${values.size}_expected_2"
                else entries[tip] = values[index]
            }
        }
        section(advice.recommendedActivities, HomeTip.OUTING, HomeTip.EVERYDAY)
        section(advice.unrecommendedActivities, HomeTip.CAUTION_ONE, HomeTip.CAUTION_TWO)
        section(advice.whatToBring, HomeTip.WEAR, HomeTip.BRING)
        return checkEntries(entries, issues, emptyMap())
    }

    fun validate(advice: Suggestions): Suggestions = review(advice).requireComplete()

    fun repairInstructions(review: HomeAdviceReview) = buildString {
        append("Fill only these JSON string fields in $language. Each value is one complete sentence ending in punctuation. ")
        append("Give a practical action and a short reason using only the reported weather. Use distinct ideas, no named places. ")
        append(review.issues.keys.joinToString { "${it.key}: ${it.role}" })
        if (review.issues.keys.any { it == HomeTip.CAUTION_ONE || it == HomeTip.CAUTION_TWO }) {
            cautionOpenings.firstOrNull()?.let { append(". Start each caution with \"$it\" followed by the activity") }
        }
        append(". Return only the JSON object.")
    }

    fun repairSchema(review: HomeAdviceReview): Map<String, Any> {
        val fields = review.issues.keys.associate { it.key to mapOf("type" to "string") }
        return mapOf("type" to "object", "properties" to fields, "required" to fields.keys.toList(), "additionalProperties" to false)
    }

    fun mergeRepair(first: HomeAdviceReview, raw: String): HomeAdviceReview {
        val replacements = jsonObject(raw)
            ?: throw InvalidHomeAdvice(AdviceProblem.JSON, "repair for ${first.describeIssues()}", first.suggestions())
        val entries = first.issues.keys.associateWith { tip ->
            (replacements[tip.key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        }
        return checkEntries(entries, emptyMap(), first.accepted)
    }

    private fun checkEntries(
        entries: Map<HomeTip, String>,
        initialIssues: Map<HomeTip, String>,
        kept: Map<HomeTip, String>
    ): HomeAdviceReview {
        val accepted = kept.toMutableMap()
        val issues = initialIssues.toMutableMap()
        fun opening(text: String): String? {
            val prefix = cautionOpenings.firstOrNull { text.startsWith("$it ", ignoreCase = true) } ?: return null
            if (prefix in listOf("Do not", "Don't", "Don’t")) {
                val nextWord = text.drop(prefix.length).trimStart().substringBefore(' ').lowercase(Locale.ROOT)
                if (nextWord in listOf("forget", "miss", "hesitate", "skip", "avoid")) return null
            }
            return prefix
        }
        fun key(text: String) = text.drop(opening(text)?.length ?: 0).trimEnd { it in punctuation }.trim().lowercase(Locale.ROOT)
        val seen = kept.values.mapTo(mutableSetOf(), ::key)
        for ((tip, value) in entries) {
            val text = value.trim()
            val warning = tip == HomeTip.CAUTION_ONE || tip == HomeTip.CAUTION_TWO
            val normalized = key(text)
            val issue = when {
                text.isBlank() -> "empty"
                '\n' in text || '\r' in text -> "multiple_lines"
                text.last() !in punctuation || text.endsWith("...") -> "sentence_ending"
                normalized.none { it.isLetterOrDigit() } -> "empty"
                warning && cautionOpenings.isNotEmpty() && opening(text) == null -> "warning_wording"
                !seen.add(normalized) -> "duplicate"
                else -> null
            }
            if (issue == null) accepted[tip] = text else issues[tip] = issue
        }
        return HomeAdviceReview(accepted, issues)
    }

    private fun jsonObject(raw: String): JsonObject? = try {
        val body = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        Json.parseToJsonElement(body) as? JsonObject
    } catch (_: SerializationException) {
        null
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
