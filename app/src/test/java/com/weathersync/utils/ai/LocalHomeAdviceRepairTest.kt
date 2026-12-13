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
        "Take a short walk close to shelter — the outside air is cool.",
        "Read a book indoors — the outside weather is cool and rainy.",
        "Avoid light clothing — the outside air temperature is low.",
        "Avoid standing outdoors for long periods — the air is cool.",
        "Wear a waterproof jacket — slight rain can dampen your clothes.",
        "Bring an umbrella — slight rain can dampen your belongings."
    )
    private val advice = Suggestions(recommendedActivities = replies.take(2),
        unrecommendedActivities = replies.subList(2, 4), whatToBring = replies.takeLast(2))
    private val lines = replies.mapIndexed { i, text -> "${HomeTip.entries[i].key}: $text" }
    private val activities = lines.take(4).joinToString("\n")
    private val equipment = lines.takeLast(2).joinToString("\n")

    @Test fun twoCardsPreserveRoleOrderAndReturnOnlyOriginalModelText() = runTest {
        var calls = 0
        val replay = mutableListOf<String>()
        val raw = generateLocalHomeAdvice(options.copy(replayOutput = replay::add)) { instructions, weather, limit, schema ->
            val tips = if (calls == 0) HomeTip.entries.take(4) else HomeTip.entries.takeLast(2)
            assertEquals(contract.instructionsFor(tips), instructions)
            assertEquals(options.prompt, weather)
            assertEquals(64 * tips.size, limit)
            for (reply in replies) assertFalse(instructions.contains(reply) || schema.contains(reply))
            val response = if (calls++ == 0) activities else equipment
            val fields = Json.parseToJsonElement(schema).jsonObject.getValue("properties").jsonObject
            assertEquals(tips.map { it.key }.toSet(), fields.keys)
            response
        }
        assertEquals(2, calls)
        assertEquals(advice, contract.decode(raw))
        assertEquals(setOf("recommendedActivities", "unrecommendedActivities", "whatToBring"),
            Json.parseToJsonElement(raw).jsonObject.keys)
        assertEquals(listOf(activities, equipment), replay.map { it.substringAfter(" reply:\n") })
    }

    @Test fun aTruncatedCardKeepsOnlyFinishedLinesAndNeverRunsARepair() = runTest {
        var calls = 0
        val failure = assertFailsWith<InvalidHomeAdvice> {
            generateLocalHomeAdvice(options) { _, _, _, _ ->
                if (++calls == 1) lines.first() + "\neveryday: The cold air means you should" else equipment
            }
        }
        assertEquals(2, calls)
        assertEquals(advice.copy(recommendedActivities = replies.take(1), unrecommendedActivities = emptyList()), failure.accepted)
        assertTrue(failure.message!!.contains("everyday=invalid_line"))
    }

    @Test fun missingOrRepeatedKeysCannotShiftAnotherRoleOrOverwriteAnEarlierLine() = runTest {
        val failure = assertFailsWith<InvalidHomeAdvice> {
            generateLocalHomeAdvice(options) { _, _, limit, _ ->
                if (limit == 256) listOf(lines[2], lines[1], lines[2], lines[3]).joinToString("\n") else equipment
            }
        }
        assertEquals(advice.copy(recommendedActivities = listOf(replies[1]),
            unrecommendedActivities = listOf(replies[3])), failure.accepted)
    }

    @Test fun aDuplicateActionAcrossCardsIsRejectedEvenWithDifferentReasons() = runTest {
        val failure = assertFailsWith<InvalidHomeAdvice> {
            generateLocalHomeAdvice(options) { _, _, limit, _ ->
                if (limit == 256) activities else equipment.replace("Wear a waterproof jacket", "Read a book indoors")
            }
        }
        assertTrue(failure.message!!.contains("wear=duplicate"))
        assertEquals(advice.copy(whatToBring = replies.takeLast(1)), failure.accepted)
    }

    @Test fun anUnexplainedItemCannotPassEvenInAnUnlistedLanguage() = runTest {
        val spanish = options.copy(language = "es")
        val failure = assertFailsWith<InvalidHomeAdvice> {
            generateLocalHomeAdvice(spanish) { instructions, _, limit, _ ->
                assertTrue(instructions.contains("Spanish"))
                if (limit == 256) "" else "wear: Lleva una chaqueta impermeable con una capucha de tela.\n" +
                    "bring: Lleva el paraguas — la lluvia puede mojar tu mochila."
            }
        }
        assertEquals(listOf("Lleva el paraguas — la lluvia puede mojar tu mochila."), failure.accepted.whatToBring)
        assertTrue(failure.message!!.contains("wear=invalid_line"))
    }

    @Test fun anEngineFailureBeforeAnAnswerDoesNotStartContentRepair() = runTest {
        for (failure in listOf(IllegalStateException("engine unavailable"), CancellationException("Home yielded"))) {
            var calls = 0
            val thrown = assertFailsWith<Exception> {
                generateLocalHomeAdvice(options) { _, _, _, _ ->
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
            generateLocalHomeAdvice(options) { _, _, _, _ ->
                if (++calls == 1) activities else throw engineFailure
            }
        }
        assertSame(engineFailure, thrown.cause)
        assertEquals(advice.copy(whatToBring = emptyList()), thrown.accepted)
        assertEquals(2, calls)
    }

    @Test fun cancellationDuringSecondCardPropagatesEvenAfterValidSentences() = runTest {
        val cancelled = CancellationException("Home yielded to the planner")
        var calls = 0
        val thrown = assertFailsWith<CancellationException> {
            generateLocalHomeAdvice(options) { _, _, _, _ ->
                if (++calls == 1) activities else throw cancelled
            }
        }
        assertSame(cancelled, thrown)
        assertEquals(2, calls)
    }

    @Test fun aSmallerOutputBudgetRemainsBoundedAcrossBothCards() = runTest {
        val budgets = mutableListOf<Int>()
        generateLocalHomeAdvice(options.copy(maxOutputTokens = 120)) { _, _, limit, _ ->
            budgets += limit
            if (budgets.size == 1) activities else equipment
        }
        assertEquals(listOf(80, 40), budgets)
    }
}
