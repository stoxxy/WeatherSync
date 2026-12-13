package com.weathersync.features.home.domain

import java.util.Locale

/** Checks explicit claims against observations; conditional precautions are not observations. */
internal fun AdviceWeather.claimIssue(text: String): String? {
    var remaining = text
    val measurements = claimPattern("([+-]?\\d+(?:[.,]\\d+)?)\\s*(°\\s*C|km\\s*/\\s*h|км\\s*/\\s*ч)")
    for (match in measurements.findAll(text)) {
        val number = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return "unverified_number"
        val expected = if (match.groupValues[2].contains('°')) celsius else windKmh
        if (String.format(Locale.ROOT, "%.1f", number) != String.format(Locale.ROOT, "%.1f", expected))
            return "changed_measurement"
        remaining = remaining.replaceRange(match.range, " ".repeat(match.value.length))
    }
    if (remaining.any(Char::isDigit)) return "unverified_number"

    val asserted = precautionClause.replace(text, " ")
    return when {
        forecastClaim.containsMatchIn(asserted) -> "unreported_forecast"
        gustClaim.containsMatchIn(asserted) -> "unreported_gusts"
        iceClaim.containsMatchIn(asserted) -> "unreported_surface_ice"
        belowFreezingClaim.containsMatchIn(asserted) && celsius >= 0 -> "false_below_freezing"
        freezingClaim.containsMatchIn(asserted) && celsius > 0 -> "false_freezing"
        extremeHeatClaim.containsMatchIn(asserted) && celsius < 35 -> "unsupported_extreme_heat"
        extremeColdClaim.containsMatchIn(asserted) && celsius > -15 -> "unsupported_extreme_cold"
        galeClaim.containsMatchIn(asserted) && windKmh < 62 -> "unsupported_gale"
        strongWindClaim.containsMatchIn(asserted) && windKmh < 39 -> "unsupported_strong_wind"
        thunderClaim.containsMatchIn(asserted) && !storm -> "unreported_storm"
        rainClaim.containsMatchIn(asserted) && !rain && !icy && !storm -> "unreported_rain"
        snowClaim.containsMatchIn(asserted) && !snow -> "unreported_snow"
        fogClaim.containsMatchIn(asserted) && !fog -> "unreported_fog"
        else -> null
    }
}

private fun claimPattern(body: String) = Regex("(?<!\\p{L})(?:$body)(?!\\p{L})", RegexOption.IGNORE_CASE)

private val precautionClause = Regex("(?<!\\p{L})(?:" +
    "(?:if|in case of|watch for|be alert for|avoid (?=icy|ice-covered|frosty)|" +
        "jeśli|jeżeli|na wypadek|uważaj na|unikaj (?=oblodzon)|" +
        "если|на случай|следи за|избегай (?=обледенел))" +
        "[^.!?;]*?(?=(?<!\\p{L})(?:because|since|as|due to|ponieważ|gdyż|bo|потому|поскольку|из-за)(?!\\p{L})|[.!?;]|$))", RegexOption.IGNORE_CASE
)
private val thunderClaim = claimPattern("thunderstorms?|lightning|thunder|burz\\p{L}*|гроз\\p{L}*|молни\\p{L}*")
private val rainClaim = claimPattern("rain(?:s|y|ing|fall)?|drizzl\\p{L}*|deszcz\\p{L}*|mżawk\\p{L}*|дожд\\p{L}*|морос\\p{L}*")
private val snowClaim = claimPattern("snow(?:s|y|ing|fall)?|śnieg\\p{L}*|śnież\\p{L}*|снег\\p{L}*|снеж\\p{L}*")
private val fogClaim = claimPattern("fog(?:gy)?|mist(?:y)?|poor visibility|low visibility|mgł\\p{L}*|słab\\p{L}* widocznoś\\p{L}*|туман\\p{L}*|плох\\p{L}* видимост\\p{L}*")
private val gustClaim = claimPattern("gust\\p{L}*|poryw\\p{L}*|порыв\\p{L}*")
private val iceClaim = claimPattern("ice|icy|ice-covered|frost|frosty|oblodz\\p{L}*|gołoled\\p{L}*|szron\\p{L}*|л[её]д|льд\\p{L}*|обледен\\p{L}*|голол[её]д\\p{L}*|ине[йя]")
private val belowFreezingClaim = claimPattern("below freezing|below zero|sub[- ]?zero|poniżej zera|ujemn\\p{L}* temperatur\\p{L}*|temperatur\\p{L}* (?:jest |są )?ujemn\\p{L}*|ниже нуля|отрицательн\\p{L}* температур\\p{L}*|температур\\p{L}* (?:воздуха )?отрицательн\\p{L}*")
private val freezingClaim = claimPattern("freezing temperatures?|freezing weather|temperatur\\p{L}* zamarzania|морозн\\p{L}* погод\\p{L}*")
private val extremeHeatClaim = claimPattern("extreme(?:ly)? (?:heat|hot)|scorching|upał\\p{L}*|ekstremaln\\p{L}* gorąc\\p{L}*|сильн\\p{L}* жар\\p{L}*|экстремальн\\p{L}* жар\\p{L}*")
private val extremeColdClaim = claimPattern("extreme(?:ly)? cold|severe cold|bitter(?:ly)? cold|siarczyst\\p{L}* mr[oó]z\\p{L}*|ekstremaln\\p{L}* zimn\\p{L}*|сильн\\p{L}* мороз\\p{L}*|экстремальн\\p{L}* холод\\p{L}*")
private val strongWindClaim = claimPattern("strong winds?|winds? (?:is|are) strong|siln\\p{L}* wiatr\\p{L}*|wiatr\\p{L}* (?:jest |są )?siln\\p{L}*|сильн\\p{L}* ветер|сильн\\p{L}* ветр\\p{L}*|ветер (?:очень )?сильн\\p{L}*")
private val galeClaim = claimPattern("gale(?:s)?|wichur\\p{L}*|штормов\\p{L}* ветер")
private val forecastWord = "(?:rain\\p{L}*|snow\\p{L}*|wind\\p{L}*|weather|temperature\\p{L}*|cold|hot|deszcz\\p{L}*|śnieg\\p{L}*|wiatr\\p{L}*|pogod\\p{L}*|temperatur\\p{L}*|дожд\\p{L}*|снег\\p{L}*|ветер|погод\\p{L}*|температур\\p{L}*)"
private val futureWord = "(?:expected|soon|later|tomorrow|jutro|później|spodziewan\\p{L}*|завтра|позже|ожида\\p{L}*)"
private val forecastClaim = claimPattern("will (?:rain|snow|get (?:colder|warmer))|будет (?:снег|дождь)|forecast\\p{L}*|prognoz\\p{L}*|прогноз\\p{L}*|$forecastWord[^.!?;]{0,60}$futureWord|$futureWord[^.!?;]{0,60}$forecastWord")
