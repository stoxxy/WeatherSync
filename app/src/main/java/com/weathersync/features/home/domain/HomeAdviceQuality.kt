package com.weathersync.features.home.domain

import java.util.Locale

// These are tasks for the model. The action and the explanation are always generated together.
internal fun AdviceWeather.focus(tip: HomeTip): String {
    val cold = celsius < 10
    val warm = celsius >= 25
    return when (tip) {
        HomeTip.OUTING -> when {
            severe -> "Suggest a physical activity entirely indoors at home, away from outdoor hazards."
            fog -> "Suggest an indoor exercise suited to limited visibility outside."
            wet -> "Suggest a specific exercise indoors that keeps you dry."
            warm -> "Suggest a gentle recreational activity in the shade that limits heat exposure."
            cold -> "Suggest a short active outing that helps you stay warm."
            else -> "Suggest an outdoor leisure activity suited to this temperature and wind."
        }
        HomeTip.EVERYDAY -> when {
            storm -> "Suggest a practical storm preparation task inside the home, away from windows."
            severe -> "Suggest a practical household task indoors that reduces exposure to the weather."
            snow || icy -> "Suggest a useful chore at home for dealing with snow tracked inside."
            rain -> "Suggest a practical household task for drying wet belongings."
            fog -> "Suggest a practical visibility precaution before leaving home."
            windKmh >= 29 -> "Suggest a useful preparation at home to prevent wind damage."
            warm -> "Suggest a practical way to keep the home cooler in warm weather."
            cold -> "Suggest a practical food preparation task at home for a cold day."
            else -> "Suggest an everyday errand suited to the weather."
        }
        HomeTip.CAUTION_ONE -> when {
            storm -> "Name an outdoor activity to postpone because of lightning exposure."
            severe -> "Name an exposed outdoor activity to postpone in these conditions."
            snow || icy -> "Name a travel mistake to avoid during snowfall or freezing precipitation."
            rain -> "Name an outdoor activity made less practical by rain."
            warm -> "Name a strenuous activity to avoid in the heat."
            cold -> "Name a sedentary outdoor activity to avoid in the cold."
            else -> "Name a specific outdoor activity that would be uncomfortable in these conditions."
        }
        HomeTip.CAUTION_TWO -> when {
            storm -> "Name a specific unsafe place to take shelter during a thunderstorm."
            wet -> "Name a footwear mistake that leaves feet wet in this weather."
            cold -> "Name a clothing mistake that allows too much heat loss."
            warm -> "Name a clothing mistake that traps too much heat."
            else -> "Name a clothing mistake affecting comfort at this temperature."
        }
        HomeTip.WEAR -> when {
            storm -> "Recommend clothing for comfort while staying indoors at this temperature."
            cold && wet -> "Recommend a warm water-resistant outer garment."
            wet -> "Recommend a garment for protection from precipitation."
            cold -> "Recommend an insulating outer layer."
            warm -> "Recommend breathable clothing for this temperature."
            else -> "Recommend a garment suited to the wind and temperature."
        }
        HomeTip.BRING -> when {
            storm -> "Suggest a practical emergency item to keep inside the home during the storm."
            snow || icy -> "Suggest a spare accessory to keep hands warm and dry."
            rain -> "Suggest a useful accessory for keeping belongings dry in rain."
            cold -> "Suggest a small accessory to protect exposed skin from the cold."
            warm -> "Suggest a portable item that helps with hydration."
            else -> "Suggest a useful portable accessory for these conditions."
        }
    }
}

private val actionBoundary = Regex("""(?:\s+[—–-]\s+|\s+(?:because|since|as |so |to (?:stay|keep|prevent|avoid|protect)|ponieważ|bo |aby |żeby |потому|так как|чтобы|из-за))""")
private val gearOnly = Regex("""^(?:wear|bring|carry|pack|take (?:an? |your )?(?:umbrella|coat|jacket|hat|scarf|bottle)|załóż|weź (?:ze sobą )?(?:parasol|kurtk|czapk)|надень|возьми (?:с собой )?(?:зонт|куртк|шапк))""")
private val shelter = Regex("""\b(?:indoor|inside|at home|in a building|w domu|w pomieszczeni|wewnątrz|w budynku|дома|в помещени|в здании)""")
private val outside = Regex("""\b(?:outdoors?|outside|in the park|na zewnątrz|na dworze|w parku|на улице|на улицу|в парке)\b""")
private val uncovered = Regex("""\b(?:without|forget|skip|remov|bare|bez|zdejm|zapomin|без|снима|снять|забы)""")
private val winterProtection = Regex("""\b(?:hat|scarf|scarves|glove|mitten|beanie|warm (?:cloth|layer|coat|jacket)|insulated (?:coat|jacket)|czapk|szali|rękawic|ciepł|шап|шарф|перчат|вареж|т[её]пл)""")
private val modifiedProtection = Regex("""\b(?:overly|too |excess|bulky|wet |damp |soaked |zbyt|mok[rł]|za grube|мокр|влажн|слишком|чрезмерно)""")
private val repeats = listOf(
    Regex("""\b(?:read(?:ing)?\b|books?\b|czyta|książ|чита|книг)"""),
    Regex("""\b(?:movies?|watch(?:ing)? (?:a |some )?(?:film|tv)|film|telewiz|кино|фильм|телевиз)"""),
    Regex("""\b(?:walk(?:ing)?|stroll|spacer|прогул|прогуля)"""),
    Regex("""\b(?:umbrella|parasol|зонт)""")
)
private val reason = Regex(
    """\b(?:because|so|since|as|for|to|during|against|from|when|while|helps?|keeps?|protects?|prevents?|in the|in this|""" +
        """bo|ponieważ|aby|żeby|gdy|przy|przed|dzięki|podczas|ze względu|chroni|dlatego|by|""" +
        """чтобы|потому|из-за|так как|при|от|когда|во время|для|защит|сохран|помож|в такую)\b|[—–]"""
)

private fun action(text: String) = actionBoundary.split(text.lowercase(Locale.ROOT), limit = 2).first().trim().trimEnd('.', '!', '?')

// Targeted checks for common, observable mistakes. Free prose cannot be proved correct by a regex.
internal fun AdviceWeather.contentIssue(
    tip: HomeTip, text: String, kept: Map<HomeTip, String>, language: String
): String? {
    val lower = text.lowercase(Locale.ROOT)
    claimIssue(lower)?.let { return it }
    if (language !in setOf("en", "pl", "ru")) return null
    val main = action(lower)
    val activity = tip == HomeTip.OUTING || tip == HomeTip.EVERYDAY
    val warning = tip == HomeTip.CAUTION_ONE || tip == HomeTip.CAUTION_TWO
    if (activity && gearOnly.containsMatchIn(main)) return "equipment_instead_of_activity"
    if (storm && activity && (!shelter.containsMatchIn(lower) || outside.containsMatchIn(main))) return "storm_exposure"
    if (celsius < 10 && winterProtection.containsMatchIn(main) && !modifiedProtection.containsMatchIn(main)) {
        if ((warning && !uncovered.containsMatchIn(main)) ||
            (!warning && uncovered.containsMatchIn(main))) return "cold_protection_reversed"
    }
    if (tip == HomeTip.WEAR && celsius >= 25 &&
        Regex("""\b(?:heavy (?:coat|jacket)|winter coat|down jacket|kurtk\w* zimow|zimow\w* kurtk|зимн\w* куртк|пуховик)""").containsMatchIn(main)) {
        return "heat_protection_reversed"
    }
    val paired = when (tip) {
        HomeTip.EVERYDAY -> HomeTip.OUTING
        HomeTip.CAUTION_TWO -> HomeTip.CAUTION_ONE
        HomeTip.BRING -> HomeTip.WEAR
        else -> null
    }
    paired?.let { kept[it] }?.let {
        val other = action(it)
        if (main == other || repeats.any { key -> key.containsMatchIn(main) && key.containsMatchIn(other) }) return "duplicate"
    }
    if (warning && !uncovered.containsMatchIn(main)) {
        val subject = main.replaceFirst(Regex("""^(avoid|skip|unikaj|избегай)\s+"""), "")
        val proposed = listOfNotNull(kept[HomeTip.OUTING], kept[HomeTip.EVERYDAY])
        if (proposed.any { action(it) == subject }) return "conflicting_action"
    }
    if (!reason.containsMatchIn(lower)) return "missing_reason"
    return null
}
