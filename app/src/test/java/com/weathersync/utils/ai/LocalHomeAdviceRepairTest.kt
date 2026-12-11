package com.weathersync.utils.ai

import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.domain.HomeAdviceContract
import com.weathersync.features.home.domain.HomeTip
import com.weathersync.features.home.domain.InvalidHomeAdvice
import com.weathersync.utils.ai.data.GenerationOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.test.assertFailsWith

class LocalHomeAdviceRepairTest {
    private val contract = HomeAdviceContract("en")
    private val options = GenerationOptions(contract.instructions, "Air: 5.5 °C\nReported conditions: Slight rain",
        useStructuredOutput = true, maxOutputTokens = 384, language = "en")
    private val replies = listOf(
        "Take a short walk close to shelter because the outside air is cool.",
        "Read a book indoors because the outside weather is cool and rainy.",
        "Avoid light clothing because the outside air temperature is low.",
        "Avoid standing outdoors for long periods because the air is cool.",
        "Wear a waterproof jacket because slight rain can dampen your clothes.",
        "Bring an umbrella because slight rain can dampen your belongings."
    )
    private val advice = Suggestions(recommendedActivities = replies.take(2),
        unrecommendedActivities = replies.subList(2, 4), whatToBring = replies.takeLast(2))

    @Test fun sixIndependentQuestionsPreserveRoleOrderAndReturnTheOriginalJsonApi() = runTest {
        var calls = 0
        val replay = mutableListOf<String>()
        val raw = generateLocalHomeAdvice(options.copy(replayOutput = replay::add), onRetry = { error(it) }) { instructions, weather, limit ->
            val tip = HomeTip.entries[calls]
            assertEquals(contract.instructionsFor(tip), instructions)
            assertEquals(options.prompt, weather)
            assertEquals(64, limit)
            for (reply in replies) assertFalse(instructions.contains(reply))
            replies[calls++]
        }
        assertEquals(6, calls)
        assertEquals(advice, contract.decode(raw))
        assertEquals(setOf("recommendedActivities", "unrecommendedActivities", "whatToBring"),
            Json.parseToJsonElement(raw).jsonObject.keys)
        assertEquals(6, replay.size)
        for ((index, tip) in HomeTip.entries.withIndex()) assertTrue(replay[index].startsWith("${tip.key} first reply:"))
    }

    @Test fun onlyAnInvalidSentenceUsesTheOneGlobalRepairAndNoPreviousTextIsPassed() = runTest {
        val fragment = "The cold air means you should"
        var calls = 0
        val reports = mutableListOf<String>()
        val raw = generateLocalHomeAdvice(options, reports::add) { instructions, weather, limit ->
            calls++
            assertEquals(options.prompt, weather)
            assertEquals(64, limit)
            for (reply in replies) assertFalse(instructions.contains(reply))
            when (calls) {
                1 -> fragment
                2 -> {
                    assertEquals(contract.repairInstructions(HomeTip.OUTING, "sentence_ending"), instructions)
                    assertFalse(instructions.contains(fragment))
                    replies[0]
                }
                else -> replies[calls - 2]
            }
        }
        assertEquals(advice, contract.decode(raw))
        assertEquals(7, calls)
        assertEquals(listOf("home format=sentence-repair field=outing issue=sentence_ending"), reports)
    }

    @Test fun laterInvalidSentencesCannotStartAnotherRepairPass() = runTest {
        var calls = 0
        val failure = assertFailsWith<InvalidHomeAdvice> {
            generateLocalHomeAdvice(options, {}) { _, _, _ ->
                when (++calls) {
                    1, 2 -> "The cold air means you should"
                    3 -> replies[1]
                    4 -> replies[2]
                    5 -> "Go skating because the outside air temperature is very low."
                    6 -> replies[4]
                    7 -> replies[5]
                    else -> error("An additional repair must not run")
                }
            }
        }
        assertEquals(7, calls)
        assertEquals(advice.copy(recommendedActivities = listOf(replies[1]),
            unrecommendedActivities = listOf(replies[2])), failure.accepted)
        assertTrue(failure.message!!.contains("outing=sentence_ending"))
        assertTrue(failure.message!!.contains("caution2=warning_wording"))
    }

    @Test fun aDuplicateCanBeReplacedWithoutRegeneratingTheOtherSentences() = runTest {
        var calls = 0
        val raw = generateLocalHomeAdvice(options, {}) { _, _, _ ->
            when (++calls) {
                in 1..4 -> replies[calls - 1]
                5 -> replies[0]
                6 -> replies[4]
                7 -> replies[5]
                else -> error("Unexpected generation")
            }
        }
        assertEquals(7, calls)
        assertEquals(advice, contract.decode(raw))
    }

    @Test fun anEngineFailureBeforeAnAnswerDoesNotStartContentRepair() = runTest {
        for (failure in listOf(IllegalStateException("engine unavailable"), CancellationException("Home yielded"))) {
            var calls = 0
            val thrown = assertFailsWith<Exception> {
                generateLocalHomeAdvice(options, onRetry = { error(it) }) { _, _, _ ->
                    calls++
                    throw failure
                }
            }
            assertSame(failure, thrown)
            assertEquals(1, calls)
        }
    }

    @Test fun anEngineFailureAfterValidSentencesPreservesThemAndStops() = runTest {
        val engineFailure = IllegalStateException("engine unavailable")
        var calls = 0
        val thrown = assertFailsWith<InvalidHomeAdvice> {
            generateLocalHomeAdvice(options, {}) { _, _, _ ->
                if (++calls == 1) replies[0] else throw engineFailure
            }
        }
        assertSame(engineFailure, thrown.cause)
        assertEquals(Suggestions(recommendedActivities = listOf(replies[0])), thrown.accepted)
        assertEquals(2, calls)
    }

    @Test fun cancellationDuringRepairPropagatesWithoutGeneratingAnotherRole() = runTest {
        val cancelled = CancellationException("Home yielded to the planner")
        var calls = 0
        val thrown = assertFailsWith<CancellationException> {
            generateLocalHomeAdvice(options, {}) { _, _, _ ->
                if (++calls == 1) "The rain means you should" else throw cancelled
            }
        }
        assertSame(cancelled, thrown)
        assertEquals(2, calls)
    }

    @Test fun aSmallerOutputBudgetRemainsBoundedAcrossAllSixQuestions() = runTest {
        var total = 0
        generateLocalHomeAdvice(options.copy(maxOutputTokens = 120), onRetry = { error(it) }) { _, _, limit ->
            assertEquals(20, limit)
            val result = replies[total / 20]
            total += limit
            result
        }
        assertEquals(120, total)
    }
}
