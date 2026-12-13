package com.weathersync.utils.ai

import com.weathersync.features.activityPlanning.data.SingleForecast
import com.weathersync.features.home.domain.AdviceWeather
import com.weathersync.features.home.domain.canonicalWindUnit
import com.weathersync.features.home.domain.convertTemperature
import com.weathersync.features.home.domain.convertWindSpeed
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
    if ('\n' in sentence || sentence.any(Char::isDigit)) return false
    if (sentence.lastOrNull() !in setOf('.', '!', '?', '。', '！', '？')) return false
    val normalized = normalizedExplanation(sentence)
    if (normalized == normalizedExplanation(activity) || normalized in forecastLabels ||
        normalized in explanationInstructions) return false
    return explanationWords.findAll(sentence).count() >= 4 || explanationCjk.findAll(sentence).count() >= 12
}

internal fun SingleForecast.adviceWeather(): AdviceWeather? {
    if (temp.unit !in setOf("°C", "°F") ||
        canonicalWindUnit(windSpeed.unit) !in setOf("km/h", "m/s", "mi/h")) return null
    return AdviceWeather(
        convertTemperature((temp.value as Number).toDouble(), temp.unit, "°C"),
        convertWindSpeed((windSpeed.value as Number).toDouble(), windSpeed.unit, "km/h"),
        (weatherCode.value as Number).toInt(), hour = null
    )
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

// Reject specific unsupported claims in the supported languages. These checks are
// deliberately narrower than a semantic verifier: the model still writes the prose.
private val obscured = Regex(
    """(?<!\p{L})(?:poor|low|bad|limit\w*|impair\w*|reduc\w*|decreas\w*|restrict\w*|obscur\w*|affect\w*) (?:\w+ ){0,2}visibility(?!\p{L})|""" +
        """(?<!\p{L})visibility (?:\w+ ){0,2}(?:poor|low|bad|limited|impaired|reduced|restricted|decreased|decreases|drops)(?!\p{L})|""" +
        """(?<!\p{L})(?:hard|difficult) to see(?!\p{L})|(?:słab|ogranicz|utrudn|zmniejsz|pogorsz)\p{L}* (?:\p{L}+ )?widoczno|""" +
        """(?:плох|низк|ухудш|огранич|сниж)\p{L}* (?:\p{L}+ )?видимост"""
)
private val fog = Regex("""(?<!\p{L})(?:fog|foggy|misty|mg[łl]\p{L}*|туман\p{L}*)(?!\p{L})""")
private val snowfall = Regex("""(?<!\p{L})(?:snow|snowfall|snowing|snowy|śnie[gż]\p{L}*|сне[гж]\p{L}*)(?!\p{L})""")
private val storm = Regex("""(?<!\p{L})(?:thunderstorms?|lightning|thunder|burz\p{L}*|гроз\p{L}*)(?!\p{L})""")
private val strongWind = Regex(
    """(?<!\p{L})(?:(?:strong|high|powerful|gusty) winds?|gusts|(?:siln|mocn)\p{L}* wiatr\p{L}*|""" +
        """(?:сильн|порывист)\p{L}* ветр\p{L}*|сильный ветер)(?!\p{L})"""
)

// Each generation sees one window, so claims comparing it with other windows
// cannot be substantiated, even if an absolute probability was supplied.
private val comparesRain = Regex(
    """(?<!\p{L})(?:less|more|lower|higher|reduced|increased) (?:(?:chance|risk|probability) of )?(?:rain|precipitation)(?!\p{L})|""" +
        """(?<!\p{L})(?:rain|precipitation) (?:is )?(?:less|more) likely(?!\p{L})|""" +
        """(?<!\p{L})(?:mniejsz|większ)\p{L}* (?:szans|ryzyk)\p{L}* (?:na )?(?:deszcz|opad)|""" +
        """(?<!\p{L})(?:меньше|больше) (?:дождя|осадков)|вероятность (?:дождя|осадков) (?:выше|ниже)"""
)
private val likelyRain = Regex(
    """(?<!\p{L})(?:(?:high|significant|strong) (?:chance|risk|probability) of (?:rain|precipitation)|""" +
        """likely rain|rain (?:is |will be )?(?:likely|expected)|rainy (?:weather|conditions)|""" +
        """duże ryzyko (?:deszczu|opadów)|высокая вероятность (?:дождя|осадков))(?!\p{L})"""
)
private val downpour = Regex("""(?<!\p{L})(?:heavy rain|downpours?|torrential rain|ulew\p{L}*|ливн\p{L}*|ливень)(?!\p{L})""")
private val hotWeather = Regex(
    """(?<!\p{L})(?:(?:hot|warm) (?:weather|temperatures?|air|conditions)|upał\p{L}*|ciepł\p{L}* pogod\p{L}*|""" +
        """(?:жарк|т[её]пл)\p{L}* погод\p{L}*)(?!\p{L})"""
)
private val coldWeather = Regex(
    """(?<!\p{L})(?:(?:cold|chilly|freezing) (?:weather|temperatures?|air|conditions)|mro[zź]\p{L}*|мороз\p{L}*|холодн\p{L}* погод\p{L}*)(?!\p{L})"""
)

internal class PlannerConditions(window: List<SingleForecast>) {
    private val weather = window.mapNotNull { it.adviceWeather() }
    private val known = weather.size == window.size
    private val foggy = weather.any { it.fog }
    private val clearVisibility = !foggy && window.all { (it.visibilityMetres() ?: 0.0) >= 10_000 }
    private val lowChance = window.all { (it.precipProb.value as Number).toDouble() < 50.0 }
    private val lightWind = known && weather.all { it.windKmh < 20.0 }
    private val cold = known && weather.all { it.celsius < 10 }
    private val warm = known && weather.all { it.celsius >= 25 }

    // Give equal windows different questions, not prewritten responses. All the
    // measurements remain in the prompt so the model can weigh the whole window.
    private val topics = buildList {
        if (foggy || window.any { (it.visibilityMetres() ?: Double.MAX_VALUE) < 1000 }) add("visibility")
        if (weather.any { it.wet }) add("the forecast precipitation")
        add(when {
            cold -> "the cold air"
            warm -> "the warm air"
            else -> "air temperature"
        })
        add(if (lightWind) "the light wind" else "wind speed")
        add("the forecast sky conditions")
    }

    fun instructions(index: Int, repairing: Boolean): String {
        val offset = if (repairing) 1 else 0
        val topic = topics[(index + offset) % topics.size]
        return buildString {
            if (repairing) append("Use a different reason. ")
            append("In the language of the activity, write one short sentence explaining how ")
            append(topic)
            append(" affects this specific activity. Use only the forecast facts. ")
            if (clearVisibility) append("Visibility is good. ")
            if (lightWind) append("Wind is weak. ")
            append("No comparisons, extra hazards, measurements, numbers, dates or times.")
        }
    }

    fun supports(reason: String): Boolean {
        val text = normalizedExplanation(reason)
        if (clearVisibility && obscured.containsMatchIn(text)) return false
        if (comparesRain.containsMatchIn(text)) return false
        if (!known) return true
        if (cold && hotWeather.containsMatchIn(text)) return false
        if (warm && coldWeather.containsMatchIn(text)) return false
        if (lowChance && weather.none { it.rain || it.icy || it.storm } && likelyRain.containsMatchIn(text)) return false
        if (weather.none { it.code in setOf(65, 67, 82) || it.storm } && downpour.containsMatchIn(text)) return false
        if (!foggy && fog.containsMatchIn(text)) return false
        if (weather.none { it.snow } && snowfall.containsMatchIn(text)) return false
        if (weather.none { it.storm } && storm.containsMatchIn(text)) return false
        if (lightWind && strongWind.containsMatchIn(text)) return false
        return true
    }
}

internal suspend fun explainSelectedForecastHours(
    selected: List<Int>,
    activity: String,
    supported: (id: Int, reason: String) -> Boolean = { _, _ -> true },
    explain: suspend (id: Int, repairing: Boolean) -> String
): List<ExplainedHour> {
    val used = mutableSetOf<String>()
    var repaired = false
    val accepted = selected.distinct().mapNotNull { id ->
        fun valid(text: String) = isCompletePlannerExplanation(text, activity) &&
            normalizedExplanation(text) !in used && supported(id, text)

        var reason = explain(id, false).trim()
        if (!valid(reason)) {
            if (repaired) return@mapNotNull null
            repaired = true
            reason = explain(id, true).trim()
            if (!valid(reason)) return@mapNotNull null
        }
        used += normalizedExplanation(reason)
        ExplainedHour(id, reason)
    }
    require(accepted.isNotEmpty()) { "No complete, supported planner explanation after repair" }
    return accepted
}
