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

internal const val HOME_ADVICE_VERSION = "home-advice-4"

internal class HomeAdviceContract(private val language: String) {
    private val cautionOpenings = when (language) {
        "en" -> listOf("Avoid", "Skip", "Steer clear of", "Stay away from", "Do not", "Don't", "Don’t")
        "pl" -> listOf("Unikaj", "Zrezygnuj z", "Omiń")
        "ru" -> listOf("Избегай", "Воздержись от", "Откажись от")
        else -> emptyList()
    }
    private val punctuation = ".!?。！？؟।"
    private val words = Regex("[\\p{L}\\p{N}]+(?:['’][\\p{L}\\p{N}]+)*")

    val instructions = instructionsFor(HomeTip.entries)

    fun decode(raw: String): Suggestions {
        val obj = jsonObject(raw) ?: throw InvalidHomeAdvice(AdviceProblem.JSON, "expected a JSON object")
        return if (isLegacy(obj)) decodeLegacy(obj) else reviewFields(obj, HomeTip.entries, emptyMap()).requireComplete()
    }

    fun review(raw: String): HomeAdviceReview {
        val obj = jsonObject(raw) ?: throw InvalidHomeAdvice(AdviceProblem.JSON, "expected a JSON object")
        return reviewFields(obj, HomeTip.entries, emptyMap())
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

    fun repairInstructions(review: HomeAdviceReview) = instructionsFor(review.issues.keys)

    private fun instructionsFor(tips: Collection<HomeTip>) = buildString {
        append("Write JSON in $language. Required keys: ")
        append(tips.joinToString { "${it.key}: ${it.role}" })
        append(". Each value has this shape: {\"action\":\"...\",\"reason\":\"...\"}. ")
        append("Name the activity or item in each action. Each reason needs at least four words and final punctuation. ")
        if (tips.any { it == HomeTip.CAUTION_ONE || it == HomeTip.CAUTION_TWO }) {
            cautionOpenings.firstOrNull()?.let { append("Both caution actions must start with \"$it\" and name a plan to avoid. ") }
        }
        append("Use ordinary words and different practical ideas. Base every reason on the reported air temperature, wind or conditions. ")
        append("Unknown measurements are unavailable. Do not infer road or path surfaces, ice, gusts, UV intensity or later weather from temperature or sky conditions. ")
        append("Do not invent named places or facilities. Return only the required JSON fields, without Markdown.")
    }

    fun mergeRepair(first: HomeAdviceReview, raw: String): HomeAdviceReview {
        val replacements = jsonObject(raw)
            ?: throw InvalidHomeAdvice(AdviceProblem.JSON, "repair for ${first.describeIssues()}", first.suggestions())
        return reviewFields(replacements, first.issues.keys, first.accepted)
    }

    private fun reviewFields(
        obj: JsonObject,
        tips: Collection<HomeTip>,
        kept: Map<HomeTip, String>
    ): HomeAdviceReview {
        val entries = mutableMapOf<HomeTip, String>()
        val issues = mutableMapOf<HomeTip, String>()
        for (tip in tips) {
            val parts = obj[tip.key] as? JsonObject
            val action = (parts?.get("action") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            val reason = (parts?.get("reason") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            val actionIssue = action?.let { sentenceIssue(it, needsEnding = false) }
            val reasonIssue = reason?.let { sentenceIssue(it) ?: explanationIssue(it) }
            val issue = when {
                parts == null -> "field_shape"
                parts.keys != setOf("action", "reason") -> "field_shape"
                action.isNullOrBlank() -> "action_empty"
                reason.isNullOrBlank() -> "reason_empty"
                actionIssue != null -> "action_$actionIssue"
                reasonIssue != null -> "reason_$reasonIssue"
                action.trimEnd { it in punctuation }.equals(reason.trimEnd { it in punctuation }, ignoreCase = true) -> "reason_repeats_action"
                else -> null
            }
            if (issue != null) issues[tip] = issue
            else entries[tip] = action!!.trimEnd { it in punctuation } + " — " + reason!!
        }
        return checkEntries(entries, issues, kept)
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

    private fun sentenceIssue(text: String, needsEnding: Boolean = true): String? = when {
        text.isBlank() || text.none { it.isLetterOrDigit() } -> "empty"
        '\n' in text || '\r' in text -> "multiple_lines"
        text.endsWith("...") || (needsEnding && text.last() !in punctuation) -> "sentence_ending"
        else -> null
    }

    private fun explanationIssue(text: String): String? {
        // A separate explanation must convey more than a weather label or an item name.
        // CJK writing does not normally separate words with spaces.
        val enoughWords = words.findAll(text).take(4).count() >= 4
        val cjkCharacters = text.count {
            it in '\u3040'..'\u30ff' || it in '\u3400'..'\u9fff' || it in '\uac00'..'\ud7af'
        }
        return if (enoughWords || cjkCharacters >= 10) null else "explanation_too_short"
    }

    private fun isLegacy(obj: JsonObject) = obj.keys.any {
        it == "recommendedActivities" || it == "unrecommendedActivities" || it == "whatToBring"
    }

    private fun decodeLegacy(obj: JsonObject): Suggestions {
        fun section(name: String) = (obj[name] as? JsonArray).orEmpty().map { entry ->
            (entry as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        }
        return Suggestions(recommendedActivities = section("recommendedActivities"),
            unrecommendedActivities = section("unrecommendedActivities"), whatToBring = section("whatToBring"))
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
    return listOfNotNull(weather.time?.let { "Local time: $it" },
        "Air: $temperature", "Wind: $wind", "Reported conditions: ${weatherCodeToDescription(weather.weatherCode)}",
        "Unknown: road/path surfaces, ice, gusts, UV intensity and later weather.")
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
