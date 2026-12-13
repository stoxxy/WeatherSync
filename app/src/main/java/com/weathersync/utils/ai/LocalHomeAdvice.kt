package com.weathersync.utils.ai

import com.weathersync.features.home.domain.AdviceProblem
import com.weathersync.features.home.domain.HomeAdviceContract
import com.weathersync.features.home.domain.HomeAdviceReview
import com.weathersync.features.home.domain.HomeTip
import com.weathersync.features.home.domain.InvalidHomeAdvice
import com.weathersync.utils.ai.data.GenerationOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// Constrain the wire format only. Both sides of the dash are written by the model.
// A split response can be validated one line at a time even at the generation limit.
private const val PART = """[^\r\n:—.!?。！？؟।]+"""
private const val TIP = "$PART — $PART[.!?。！？؟।]"

private enum class HomeCard(val tips: List<HomeTip>) {
    ACTIVITIES(listOf(HomeTip.OUTING, HomeTip.EVERYDAY, HomeTip.CAUTION_ONE, HomeTip.CAUTION_TWO)),
    EQUIPMENT(listOf(HomeTip.WEAR, HomeTip.BRING));

    val schema = homeSchema(tips.map { it.key })
}

private val tipPattern = Regex(TIP)

internal suspend fun generateLocalHomeAdvice(
    options: GenerationOptions,
    answer: suspend (instructions: String, prompt: String, limit: Int, schema: String) -> String
): String {
    val contract = HomeAdviceContract(options.language, options.homeWeather)
    val tokensPerTip = minOf(64, options.maxOutputTokens / HomeTip.entries.size)
    require(tokensPerTip > 0) { "Insufficient Home token budget" }
    val accepted = mutableMapOf<HomeTip, String>()
    val issues = mutableMapOf<HomeTip, String>()

    for (card in HomeCard.entries) {
        currentCoroutineContext().ensureActive()
        val raw = try {
            answer(contract.instructionsFor(card.tips), options.prompt, tokensPerTip * card.tips.size, card.schema)
        } catch (e: Exception) {
            if (e is CancellationException || accepted.isEmpty()) throw e
            throw InvalidHomeAdvice(AdviceProblem.INCOMPLETE, "${card.name}_engine=${e.javaClass.simpleName}",
                HomeAdviceReview(accepted, issues).suggestions()).apply { initCause(e) }
        }
        currentCoroutineContext().ensureActive()
        options.replayOutput?.invoke("Home card=${card.name} reply:\n$raw")

        // Never shift a missing caution into a positive slot or silently overwrite a duplicate key.
        val lines = raw.lines().groupBy { it.substringBefore(": ") }
        for (tip in card.tips) {
            val text = lines[tip.key]?.singleOrNull()?.substringAfter(": ", "")?.trim()
            val explained = text != null && if (" — " in text) {
                tipPattern.matches(text) && text.split(" — ").all { part -> part.any(Char::isLetter) }
            } else contract.hasReasonClause(text)
            if (text == null || !explained) {
                issues[tip] = "invalid_line"
                continue
            }
            val reviewed = contract.reviewSentence(tip, text, accepted)
            accepted.putAll(reviewed.accepted)
            issues.putAll(reviewed.issues)
        }
    }
    currentCoroutineContext().ensureActive()
    return Json.encodeToString(HomeAdviceReview(accepted, issues).requireComplete())
}
