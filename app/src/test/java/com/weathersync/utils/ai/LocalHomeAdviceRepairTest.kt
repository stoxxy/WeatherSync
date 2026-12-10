package com.weathersync.utils.ai

import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.domain.HomeAdviceContract
import com.weathersync.features.home.domain.InvalidHomeAdvice
import com.weathersync.utils.ai.data.GenerationOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.test.assertFailsWith

class LocalHomeAdviceRepairTest {
    private val contract = HomeAdviceContract("en")
    private val options = GenerationOptions(contract.instructions, "Air: 5.5 °C\nReported conditions: Slight rain",
        useStructuredOutput = true, maxOutputTokens = 384, language = "en")
    private val advice = Suggestions(
        recommendedActivities = listOf("Walk a short route close to shelter.", "Run errands under cover to stay dry."),
        unrecommendedActivities = listOf("Avoid an outdoor picnic in the rain.", "Skip exposed cycling routes in the rain."),
        whatToBring = listOf("Wear a waterproof jacket to stay dry.", "Bring a bag cover to protect your things.")
    )

    @Test fun acceptsNaturalCautionsWithoutAnotherInference() = runTest {
        for (warning in listOf("Skip a picnic on wet grass.", "Do not picnic on wet grass.", "Don’t picnic on wet grass.")) {
            val original = advice.copy(unrecommendedActivities = listOf(advice.unrecommendedActivities[0], warning))
            var calls = 0
            val raw = generateLocalHomeAdvice(options, onRetry = { error(it) }) { _, _, _, _ ->
                calls++
                Json.encodeToString(original)
            }
            assertEquals(original, contract.decode(raw))
            assertEquals(1, calls)
        }
    }

    @Test fun repairsOnlyTheRejectedFieldsAndKeepsTheOtherModelText() = runTest {
        val first = advice.copy(recommendedActivities = listOf(advice.recommendedActivities[0], "The rain means you should"),
            unrecommendedActivities = listOf(advice.unrecommendedActivities[0], "Go ice skating!"),
            whatToBring = advice.whatToBring.take(1))
        var calls = 0
        val reports = mutableListOf<String>()
        val raw = generateLocalHomeAdvice(options, reports::add) { _, weather, limit, format ->
            calls++
            if (calls == 1) Json.encodeToString(first) else {
                assertTrue(weather.contains(options.prompt))
                assertTrue(weather.contains(advice.recommendedActivities[0]))
                assertTrue(limit < options.maxOutputTokens)
                val fields = Json.parseToJsonElement(format!!.schemaOrPattern).jsonObject.getValue("properties").jsonObject
                assertEquals(setOf("everyday", "caution2", "bring"), fields.keys)
                Json.encodeToString(mapOf("everyday" to advice.recommendedActivities[1],
                    "caution2" to advice.unrecommendedActivities[1], "bring" to advice.whatToBring[1],
                    "outing" to "This must never overwrite the first tip."))
            }
        }
        assertEquals(advice, contract.decode(raw))
        assertEquals(2, calls)
        val report = reports.single()
        assertTrue(report.contains("everyday=sentence_ending"))
        assertTrue(report.contains("caution2=warning_wording"))
        assertTrue(report.contains("bring=count_1_expected_2"))
        assertFalse(report.contains("Go ice skating"))
    }

    @Test fun repeatedInvalidAnswerKeepsOnlyValidatedTipsAndReportsTheField() = runTest {
        var calls = 0
        val initial = Json.encodeToString(advice).replace(Json.encodeToString(advice.whatToBring[1]), "null")
        val failure = assertFailsWith<InvalidHomeAdvice> {
            generateLocalHomeAdvice(options, {}) { _, _, _, _ ->
                if (++calls == 1) initial else Json.encodeToString(mapOf("bring" to advice.recommendedActivities[0]))
            }
        }
        assertEquals(2, calls)
        assertEquals(advice.copy(whatToBring = advice.whatToBring.take(1)), failure.accepted)
        assertTrue(failure.message!!.contains("bring=duplicate"))
        assertFalse(failure.message!!.contains(advice.recommendedActivities[0]))
    }

    @Test fun malformedFirstReplyCanBeReplacedWithSixRealModelFields() = runTest {
        var calls = 0
        val raw = generateLocalHomeAdvice(options, {}) { _, _, _, _ ->
            if (++calls == 1) "{" else Json.encodeToString(mapOf(
                "outing" to advice.recommendedActivities[0], "everyday" to advice.recommendedActivities[1],
                "caution1" to advice.unrecommendedActivities[0], "caution2" to advice.unrecommendedActivities[1],
                "wear" to advice.whatToBring[0], "bring" to advice.whatToBring[1]))
        }
        assertEquals(2, calls)
        assertEquals(advice, contract.decode(raw))
    }

    @Test fun nativeGrammarRecoveryAndContentRepairShareOneRetryBudget() = runTest {
        var calls = 0
        val partial = advice.copy(unrecommendedActivities = listOf("Don't forget to go skating!", advice.unrecommendedActivities[1]))
        val error = assertFailsWith<InvalidHomeAdvice> {
            generateLocalHomeAdvice(options, {}) { _, _, _, format ->
                calls++
                if (format != null) throw IllegalStateException("Stop: ParserTooComplex")
                Json.encodeToString(partial)
            }
        }
        assertEquals(2, calls)
        assertEquals(listOf(advice.unrecommendedActivities[1]), error.accepted.unrecommendedActivities)
        assertTrue(error.message!!.contains("caution1=warning_wording"))
    }

    @Test fun cancellationDuringRepairPropagatesWithoutStartingAnotherInference() = runTest {
        val cancelled = CancellationException("Home yielded to the planner")
        var calls = 0
        val thrown = assertFailsWith<CancellationException> {
            generateLocalHomeAdvice(options, {}) { _, _, _, _ ->
                if (++calls == 1) Json.encodeToString(advice.copy(whatToBring = emptyList()))
                else throw cancelled
            }
        }
        assertSame(cancelled, thrown)
        assertEquals(2, calls)
    }
}
