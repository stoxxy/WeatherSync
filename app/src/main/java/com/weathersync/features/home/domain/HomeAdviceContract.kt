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

internal enum class HomeTip(val key: String, val question: String) {
    OUTING("outing", "Recommend one worthwhile activity appropriate for the reported weather."),
    EVERYDAY("everyday", "Suggest a practical everyday task suited to the weather."),
    CAUTION_ONE("caution1", "Name an unsuitable activity in these conditions."),
    CAUTION_TWO("caution2", "Name a practical mistake to avoid in these conditions."),
    WEAR("wear", "Recommend one specific garment to wear in this weather."),
    BRING("bring", "Recommend a useful item to carry in this weather.")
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

internal const val HOME_ADVICE_VERSION = "home-advice-6"

internal class HomeAdviceContract(
    private val language: String,
    private val weather: AdviceWeather? = null
) {
    private val cautionOpenings = when (language) {
        "en" -> listOf("Avoid", "Skip", "Steer clear of", "Stay away from", "Do not", "Don't", "Don’t")
        "pl" -> listOf("Unikaj", "Zrezygnuj z", "Omiń")
        "ru" -> listOf("Избегай", "Воздержись от", "Откажись от")
        else -> emptyList()
    }
    private val punctuation = ".!?。！？؟।"
    private val words = Regex("[\\p{L}\\p{N}]+(?:['’][\\p{L}\\p{N}]+)*")
    private val languageName = Locale.forLanguageTag(language).getDisplayLanguage(Locale.ENGLISH)
        .ifBlank { language }

    val instructions = "Write one short $languageName sentence giving a specific action and explaining why it helps in the reported conditions. " +
        "Use words only. No forecasts, numbers or extra conditions."

    fun instructionsFor(tip: HomeTip): String {
        val opening = when (tip) {
            HomeTip.CAUTION_ONE, HomeTip.CAUTION_TWO -> cautionOpenings.firstOrNull()
            HomeTip.WEAR -> when (language) {
                "en" -> "Wear"
                "pl" -> "Załóż"
                "ru" -> "Надень"
                else -> null
            }
            HomeTip.BRING -> when (language) {
                "en" -> "Bring"
                "pl" -> "Weź"
                "ru" -> "Возьми"
                else -> null
            }
            else -> null
        }
        val question = (weather?.focus(tip) ?: tip.question) + (opening?.let { " Start with $it." } ?: "")
        return "$question $instructions"
    }

    fun repairInstructions(tip: HomeTip, issue: String): String {
        val correction = when (issue) {
            "duplicate", "equipment_instead_of_activity" -> "Invent a different action appropriate to this task."
            "storm_exposure" -> "Explicitly stay inside a building."
            "cold_protection_reversed" -> "Keep warm layers on. Focus on insufficient protection."
            "heat_protection_reversed" -> "Focus on preventing overheating."
            "warning_wording", "positive_wording" -> "Follow the requested opening and direction of the advice."
            "tip_too_short", "sentence_ending", "missing_reason" ->
                "Include the practical effect of the weather in the same full sentence, ending with a period."
            else -> "Only describe the reported weather. Omit measurements and unsupported claims."
        }
        return instructionsFor(tip) + " " + correction
    }

    fun decode(raw: String): Suggestions {
        val body = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val obj = try { Json.parseToJsonElement(body) as? JsonObject } catch (_: SerializationException) { null }
            ?: throw InvalidHomeAdvice(AdviceProblem.JSON, "expected a JSON object")
        fun section(name: String) = (obj[name] as? JsonArray).orEmpty().map { entry ->
            (entry as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        }
        return Suggestions(recommendedActivities = section("recommendedActivities"),
            unrecommendedActivities = section("unrecommendedActivities"), whatToBring = section("whatToBring"))
    }

    fun reviewSentence(tip: HomeTip, raw: String, kept: Map<HomeTip, String>): HomeAdviceReview {
        val text = raw.trim()
        val positive = tip == HomeTip.OUTING || tip == HomeTip.EVERYDAY
        val issue = sentenceIssue(text) ?: detailIssue(text) ?:
            (if (positive && opening(text) != null) "positive_wording" else null) ?:
            weather?.contentIssue(tip, text, kept, language)
        val entries = if (issue == null) mapOf(tip to text) else emptyMap()
        val issues = if (issue == null) emptyMap() else mapOf(tip to issue)
        return checkEntries(entries, issues, kept)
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

    private fun checkEntries(
        entries: Map<HomeTip, String>,
        initialIssues: Map<HomeTip, String>,
        kept: Map<HomeTip, String>
    ): HomeAdviceReview {
        val accepted = kept.toMutableMap()
        val issues = initialIssues.toMutableMap()
        fun key(text: String) = text.drop(opening(text)?.length ?: 0).substringBefore(" — ")
            .trimEnd { it in punctuation }.trim().lowercase(Locale.ROOT)
        val seen = kept.values.mapTo(mutableSetOf(), ::key)
        for ((tip, value) in entries) {
            val text = value.trim()
            val warning = tip == HomeTip.CAUTION_ONE || tip == HomeTip.CAUTION_TWO
            val normalized = key(text)
            val issue = sentenceIssue(text) ?: when {
                normalized.none { it.isLetterOrDigit() } -> "empty"
                warning && cautionOpenings.isNotEmpty() && opening(text) == null -> "warning_wording"
                !seen.add(normalized) -> "duplicate"
                else -> null
            }
            if (issue == null) accepted[tip] = text else issues[tip] = issue
        }
        return HomeAdviceReview(accepted, issues)
    }

    private fun opening(text: String): String? {
        val prefix = cautionOpenings.firstOrNull { text.startsWith("$it ", ignoreCase = true) } ?: return null
        if (prefix in listOf("Do not", "Don't", "Don’t")) {
            val nextWord = text.drop(prefix.length).trimStart().substringBefore(' ').lowercase(Locale.ROOT)
            if (nextWord in listOf("forget", "miss", "hesitate", "skip", "avoid")) return null
        }
        return prefix
    }

    private fun sentenceIssue(text: String): String? = when {
        text.isBlank() || text.none { it.isLetterOrDigit() } -> "empty"
        '\n' in text || '\r' in text -> "multiple_lines"
        text.endsWith("...") || text.last() !in punctuation -> "sentence_ending"
        else -> null
    }

    private fun detailIssue(text: String): String? {
        // This length heuristic filters bare label-like output. It does not prove
        // that a sentence explains the weather or is semantically correct.
        // CJK writing does not normally separate words with spaces.
        val enoughWords = words.findAll(text).take(6).count() >= 6
        val cjkCharacters = text.count {
            it in '\u3040'..'\u30ff' || it in '\u3400'..'\u9fff' || it in '\uac00'..'\ud7af'
        }
        return if (enoughWords || cjkCharacters >= 20) null else "tip_too_short"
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
    return listOfNotNull(weather.time?.let { "Local time: $it" },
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
