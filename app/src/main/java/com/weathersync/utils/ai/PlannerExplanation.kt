package com.weathersync.utils.ai

import com.weathersync.features.activityPlanning.data.SingleForecast
import com.weathersync.utils.weather.canonicalWindUnit
import com.weathersync.utils.weather.convertTemperature
import com.weathersync.utils.weather.convertWindSpeed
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
    if ('\n' in sentence || sentence.any(Char::isDigit)) return false
    if (sentence.lastOrNull() !in setOf('.', '!', '?', '。', '！', '？', '؟', '।')) return false
    val normalized = normalizedExplanation(sentence)
    if (normalized == normalizedExplanation(activity) || normalized in forecastLabels ||
        normalized in explanationInstructions) return false
    return explanationWords.findAll(sentence).count() >= 4 || sentence.count { Character.getType(it) == Character.OTHER_LETTER.toInt() } >= 8
}

internal data class AdviceWeather(val celsius: Double, val windKmh: Double, val code: Int) {
    val storm = code in setOf(95, 96, 99)
    val snow = code in 71..77 || code == 85 || code == 86
    val rain = code in 51..55 || code in 61..65 || code in 80..82
    val icy = code in setOf(56, 57, 66, 67)
    val fog = code == 45 || code == 48
}

internal fun SingleForecast.adviceWeather(): AdviceWeather? {
    if (temp.unit !in setOf("°C", "°F") ||
        canonicalWindUnit(windSpeed.unit) !in setOf("km/h", "m/s", "mi/h")) return null
    return AdviceWeather(
        convertTemperature((temp.value as Number).toDouble(), temp.unit, "°C"),
        convertWindSpeed((windSpeed.value as Number).toDouble(), windSpeed.unit, "km/h"),
        (weatherCode.value as Number).toInt()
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
    private val foggy = weather.any { it.fog } ||
        window.any { it.startSkyCode == 45 || it.startSkyCode == 48 }
    private val clearVisibility = !foggy && window.all { (it.visibilityMetres() ?: 0.0) >= 10_000 }
    private val lowChance = window.all { (it.precipProb.value as Number).toDouble() < 50.0 }
    private val lightWind = known && weather.all { it.windKmh < 20.0 }
    private val cold = known && weather.all { it.celsius < 10 }
    private val warm = known && weather.all { it.celsius >= 25 }

    fun supports(reason: String, event: SingleForecast? = null): Boolean {
        val text = normalizedExplanation(reason)
        if (clearVisibility && obscured.containsMatchIn(text)) return false
        if (comparesRain.containsMatchIn(text)) return false
        if (!known) return true
        if (cold && hotWeather.containsMatchIn(text)) return false
        if (warm && coldWeather.containsMatchIn(text)) return false
        if (lowChance && weather.none { it.rain || it.icy || it.storm } && likelyRain.containsMatchIn(text)) return false
        // Only event references may rely on a neighbouring row. Measurements
        // such as wind, temperature and visibility still describe the window.
        val boundary = event?.adviceWeather()
        fun occurs(inWindow: Boolean, atBoundary: Boolean) =
            if (event == null) inWindow else !inWindow && atBoundary
        fun heavy(w: AdviceWeather) = w.code in setOf(65, 67, 82) || w.storm
        if (downpour.containsMatchIn(text) && !occurs(weather.any(::heavy), boundary?.let(::heavy) == true)) return false
        if (fog.containsMatchIn(text) && !occurs(foggy, boundary?.fog == true ||
                event?.startSkyCode == 45 || event?.startSkyCode == 48)) return false
        if (snowfall.containsMatchIn(text) && !occurs(weather.any { it.snow }, boundary?.snow == true)) return false
        if (storm.containsMatchIn(text) && !occurs(weather.any { it.storm }, boundary?.storm == true)) return false
        if (lightWind && strongWind.containsMatchIn(text)) return false
        return true
    }
}
