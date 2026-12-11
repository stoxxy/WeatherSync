package com.weathersync.utils.ai

import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.domain.HomeAdviceContract
import com.weathersync.features.home.domain.InvalidHomeAdvice
import com.weathersync.utils.ai.data.GenerationOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.test.assertFailsWith

class LocalHomeAdviceRepairTest {
    private val contract = HomeAdviceContract("en")
    private val options = GenerationOptions(contract.instructions, "Air: 5.5 °C\nReported conditions: Slight rain",
        useStructuredOutput = true, maxOutputTokens = 384, language = "en")
    private val fields = mapOf(
        "outing" to mapOf("action" to "Walk a short route close to shelter", "reason" to "Rain can make long outings uncomfortable."),
        "everyday" to mapOf("action" to "Run errands under cover", "reason" to "Rain can soak exposed shopping."),
        "caution1" to mapOf("action" to "Avoid an outdoor picnic", "reason" to "Rain can leave seating wet."),
        "caution2" to mapOf("action" to "Skip exposed cycling routes", "reason" to "Rain can make a ride uncomfortable."),
        "wear" to mapOf("action" to "Wear a waterproof jacket", "reason" to "Rain can dampen your clothes."),
        "bring" to mapOf("action" to "Bring a bag cover", "reason" to "Rain can wet your belongings.")
    )
    private val advice = Suggestions(
        recommendedActivities = listOf("Walk a short route close to shelter — Rain can make long outings uncomfortable.",
            "Run errands under cover — Rain can soak exposed shopping."),
        unrecommendedActivities = listOf("Avoid an outdoor picnic — Rain can leave seating wet.",
            "Skip exposed cycling routes — Rain can make a ride uncomfortable."),
        whatToBring = listOf("Wear a waterproof jacket — Rain can dampen your clothes.",
            "Bring a bag cover — Rain can wet your belongings.")
    )

    @Test fun acceptsNaturalCautionsWithoutAnotherInference() = runTest {
        for (warning in listOf("Skip a picnic on wet grass", "Do not picnic on wet grass", "Don’t picnic on wet grass")) {
            val source = fields + ("caution2" to (fields.getValue("caution2") + ("action" to warning)))
            var calls = 0
            val raw = generateLocalHomeAdvice(options, onRetry = { error(it) }) { _, _, _ ->
                calls++
                Json.encodeToString(source)
            }
            val expected = advice.copy(unrecommendedActivities = listOf(advice.unrecommendedActivities[0],
                "$warning — Rain can make a ride uncomfortable."))
            assertEquals(expected, contract.decode(raw))
            assertEquals(1, calls)
        }
    }

    @Test fun repairsOnlyRejectedFieldsWithoutFeedingBackTheFirstModelText() = runTest {
        val first = fields.minus("bring") + mapOf(
            "everyday" to (fields.getValue("everyday") + ("reason" to "The rain means you should")),
            "caution2" to (fields.getValue("caution2") + ("action" to "Go ice skating"))
        )
        var calls = 0
        val reports = mutableListOf<String>()
        val raw = generateLocalHomeAdvice(options, reports::add) { instructions, weather, limit ->
            calls++
            if (calls == 1) Json.encodeToString(first) else {
                assertTrue(weather.contains(options.prompt))
                for (text in fields.values) assertFalse(weather.contains(text.getValue("action")))
                assertTrue(weather.contains("outing, caution1, wear"))
                assertTrue(limit < options.maxOutputTokens)
                val required = setOf("everyday", "caution2", "bring")
                for (role in required) assertTrue(instructions.contains("$role:"))
                assertFalse(instructions.contains("outing:"))
                assertTrue(instructions.contains("Do not infer road or path surfaces, ice, gusts, UV intensity or later weather"))
                val repair = fields.filterKeys { it in required } +
                    ("outing" to mapOf("action" to "This must never overwrite the first tip", "reason" to "The air is cool."))
                Json.encodeToString(repair)
            }
        }
        assertEquals(advice, contract.decode(raw))
        assertEquals(2, calls)
        val report = reports.single()
        assertTrue(report.contains("everyday=reason_sentence_ending"))
        assertTrue(report.contains("caution2=warning_wording"))
        assertTrue(report.contains("bring=field_shape"))
        assertFalse(report.contains("Go ice skating"))
    }

    @Test fun repeatedInvalidAnswerKeepsOnlyValidatedTipsAndReportsTheField() = runTest {
        var calls = 0
        val initial = fields + ("bring" to (fields.getValue("bring") + ("reason" to "")))
        val failure = assertFailsWith<InvalidHomeAdvice> {
            generateLocalHomeAdvice(options, {}) { _, _, _ ->
                if (++calls == 1) Json.encodeToString(initial) else Json.encodeToString(mapOf(
                    "bring" to mapOf("action" to fields.getValue("outing").getValue("action"),
                        "reason" to "A different explanation cannot make this another action.")))
            }
        }
        assertEquals(2, calls)
        assertEquals(advice.copy(whatToBring = advice.whatToBring.take(1)), failure.accepted)
        assertTrue(failure.message!!.contains("bring=duplicate"))
        assertFalse(failure.message!!.contains(fields.getValue("outing").getValue("action")))
    }

    @Test fun malformedFirstReplyCanBeReplacedWithSixRealModelFields() = runTest {
        var calls = 0
        val raw = generateLocalHomeAdvice(options, {}) { _, _, _ ->
            if (++calls == 1) "{" else Json.encodeToString(fields)
        }
        assertEquals(2, calls)
        assertEquals(advice, contract.decode(raw))
    }

    @Test fun plainJsonReturnsTheValidatedRolesInOneCanonicalFormat() = runTest {
        val source = Json.parseToJsonElement(Json.encodeToString(fields)).jsonObject.toMutableMap().apply {
            put("recommendedActivities", JsonArray(listOf(JsonPrimitive("An extra legacy section must not replace the validated roles."))))
        }
        var calls = 0
        val raw = generateLocalHomeAdvice(options, {}) { _, _, _ ->
            calls++
            JsonObject(source).toString()
        }
        assertEquals(1, calls)
        assertEquals(advice, contract.decode(raw))
        assertEquals(setOf("recommendedActivities", "unrecommendedActivities", "whatToBring"),
            Json.parseToJsonElement(raw).jsonObject.keys)
        assertFalse(raw.contains("An extra legacy section"))
    }

    @Test fun aRepeatedInvalidContentReplyStopsAfterOneRepair() = runTest {
        var calls = 0
        val partial = fields + ("caution1" to (fields.getValue("caution1") + ("action" to "Don't forget to go skating")))
        val error = assertFailsWith<InvalidHomeAdvice> {
            generateLocalHomeAdvice(options, {}) { _, _, _ ->
                calls++
                Json.encodeToString(partial)
            }
        }
        assertEquals(2, calls)
        assertEquals(listOf(advice.unrecommendedActivities[1]), error.accepted.unrecommendedActivities)
        assertTrue(error.message!!.contains("caution1=warning_wording"))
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

    @Test fun anEngineFailureDuringRepairPreservesTheAcceptedTips() = runTest {
        val engineFailure = IllegalStateException("engine unavailable")
        var calls = 0
        val thrown = assertFailsWith<InvalidHomeAdvice> {
            generateLocalHomeAdvice(options, {}) { _, _, _ ->
                if (++calls == 1) Json.encodeToString(fields.minus("bring"))
                else throw engineFailure
            }
        }
        assertSame(engineFailure, thrown.cause)
        assertEquals(advice.copy(whatToBring = advice.whatToBring.take(1)), thrown.accepted)
        assertEquals(2, calls)
    }

    @Test fun cancellationDuringRepairPropagatesWithoutStartingAnotherInference() = runTest {
        val cancelled = CancellationException("Home yielded to the planner")
        var calls = 0
        val thrown = assertFailsWith<CancellationException> {
            generateLocalHomeAdvice(options, {}) { _, _, _ ->
                if (++calls == 1) Json.encodeToString(fields.minus("bring"))
                else throw cancelled
            }
        }
        assertSame(cancelled, thrown)
        assertEquals(2, calls)
    }
}
