package com.weathersync.features.home.domain

import java.util.Locale

// Only constrain exposure and the role of each line. Gemma invents the actions,
// including how the same everyday task could change with the reported conditions.
internal fun AdviceWeather.focus(tip: HomeTip): String {
    val exposure = when {
        severe -> "Stay explicitly indoors at home, away from outdoor hazards."
        hour != null && (hour < 6 || hour >= 22) -> "Respect the late hour."
        wet -> "Choose a sheltered or indoor activity to stay dry."
        fog -> "Account for reduced visibility."
        else -> "Consider the temperature and wind."
    }
    if (storm && (tip == HomeTip.OUTING || tip == HomeTip.EVERYDAY)) {
        val subject = if (tip == HomeTip.OUTING) "a leisure activity" else "a quiet personal activity you can do seated indoors"
        return "Choose $subject. Explicitly include the word for indoors in the action itself. Explain the benefit of shelter from lightning."
    }
    return when (tip) {
        HomeTip.OUTING -> "Name one specific low-risk hobby the reader can do for fun right now. $exposure"
        HomeTip.EVERYDAY -> "Name a different practical everyday task. $exposure"
        HomeTip.CAUTION_ONE -> "An unsuitable outdoor activity. Explain the immediate discomfort."
        HomeTip.CAUTION_TWO -> "A different mistake about exposure to the reported conditions."
        HomeTip.WEAR -> when {
            storm -> "Recommend clothing for comfort while staying indoors at this temperature."
            celsius < 10 && wet -> "Recommend a warm water-resistant outer garment."
            wet -> "Recommend a garment for protection from precipitation."
            celsius < 10 -> "Recommend an insulating outer layer."
            celsius >= 25 -> "Recommend breathable clothing for this temperature."
            else -> tip.question
        }
        HomeTip.BRING -> if (severe) "Suggest a useful item to keep indoors at hand."
            else "Suggest a practical accessory to carry, distinct from the garment."
    }
}

private val actionBoundary = Regex("""(?:\s+[—–-]\s+|\s+(?:because|since|as |so |to (?:stay|keep|prevent|avoid|protect)|ponieważ|bo |aby |żeby |потому|так как|чтобы|из-за))""")
private val gearOnly = Regex("""^(?:wear|bring|carry|pack|take (?:an? |your )?(?:umbrella|coat|jacket|hat|scarf|bottle)|załóż|weź (?:ze sobą )?(?:parasol|kurtk|czapk)|надень|возьми (?:с собой )?(?:зонт|куртк|шапк))""")
private val shelter = Regex("""(?<!\p{L})(?:indoor|inside|at home|in a building|w domu|w pomieszczeni|wewnątrz|w budynku|дома|в помещени|в здании)""")
private val outside = Regex("""(?<!\p{L})(?:outdoors?|outside|in the park|na zewnątrz|na dworze|w parku|на улице|на улицу|в парке)(?!\p{L})""")
private val uncovered = Regex("""(?<!\p{L})(?:without|forget|skip|remov|bare|bez|zdejm|zapomin|без|снима|снять|забы)""")
private val winterProtection = Regex("""(?<!\p{L})(?:hat|scarf|scarves|glove|mitten|beanie|warm (?:cloth|layer|coat|jacket)|insulated (?:coat|jacket)|czapk|szali|rękawic|ciepł|шап|шарф|перчат|вареж|т[её]пл)""")
private val modifiedProtection = Regex("""(?<!\p{L})(?:overly|too |excess|bulky|wet |damp |soaked |zbyt|mok[rł]|za grube|мокр|влажн|слишком|чрезмерно)""")
private val repeats = listOf(
    Regex("""(?<!\p{L})(?:read(?:ing)?(?!\p{L})|books?(?!\p{L})|czyta|książ|чита|книг)"""),
    Regex("""(?<!\p{L})(?:movies?|watch(?:ing)? (?:a |some )?(?:film|tv)|film|telewiz|кино|фильм|телевиз)"""),
    Regex("""(?<!\p{L})(?:walk(?:ing)?|stroll|spacer|прогул|прогуля)"""),
    Regex("""(?<!\p{L})(?:umbrella|parasol|зонт)""")
)
private val reason = Regex(
    """(?<!\p{L})(?:because|so|since|as|for|to|during|against|from|when|while|helps?|keeps?|protects?|prevents?|in the|in this|""" +
        """bo|ponieważ|aby|żeby|gdy|przy|przed|dzięki|podczas|ze względu|chroni|dlatego|by|""" +
        """чтобы|потому|из-за|так как|при|от|когда|во время|для|защит|сохран|помож|в такую)(?!\p{L})|[—–]"""
)

private fun action(text: String) = actionBoundary.split(text.lowercase(Locale.ROOT), limit = 2).first().trim().trimEnd('.', '!', '?')

// Targeted checks for common, observable mistakes. Free prose cannot be proved correct by a regex.
internal fun AdviceWeather.contentIssue(
    tip: HomeTip, text: String, kept: Map<HomeTip, String>, language: String, opening: String? = null
): String? {
    val lower = text.lowercase(Locale.ROOT)
    claimIssue(lower)?.let { return it }
    if (language !in setOf("en", "pl", "ru")) return null
    val main = action(lower)
    val activity = tip == HomeTip.OUTING || tip == HomeTip.EVERYDAY
    val warning = tip == HomeTip.CAUTION_ONE || tip == HomeTip.CAUTION_TWO
    val actionText = if (warning) action(text.drop(opening?.length ?: 0).trimStart()) else main
    if (activity && gearOnly.containsMatchIn(main)) return "equipment_instead_of_activity"
    if (storm && activity && (!shelter.containsMatchIn(lower) || outside.containsMatchIn(main))) return "storm_exposure"
    if (celsius < 10 && winterProtection.containsMatchIn(main) && !modifiedProtection.containsMatchIn(main)) {
        if ((warning && !uncovered.containsMatchIn(actionText)) ||
            (!warning && uncovered.containsMatchIn(actionText))) return "cold_protection_reversed"
    }
    if (tip == HomeTip.WEAR && celsius >= 25 &&
        Regex("""(?<!\p{L})(?:heavy (?:coat|jacket)|winter coat|down jacket|kurtk\p{L}* zimow|zimow\p{L}* kurtk|зимн\p{L}* куртк|пуховик)""").containsMatchIn(main)) {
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
    if (warning && !uncovered.containsMatchIn(actionText)) {
        val subject = main.replaceFirst(Regex("""^(avoid|skip|unikaj|избегай)\s+"""), "")
        val proposed = listOfNotNull(kept[HomeTip.OUTING], kept[HomeTip.EVERYDAY])
        if (proposed.any { action(it) == subject }) return "conflicting_action"
    }
    if (!reason.containsMatchIn(lower)) return "missing_reason"
    return null
}
