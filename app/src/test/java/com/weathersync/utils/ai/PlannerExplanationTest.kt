package com.weathersync.utils.ai

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import kotlin.test.assertFailsWith

class PlannerExplanationTest {
    @Test fun rejectsActivityWeatherAndInstructionLabels() {
        for (reason in listOf(
            "Walking", "Walking.", "Snow grains", "Snow grains.",
            "Thunderstorm with slight hail.",
            "Short qualitative reason in the request language.",
            "Dry weather makes walking more comfortable"
        )) {
            assertFalse(reason, isCompletePlannerExplanation(reason, "walking"))
        }
        assertFalse(isCompletePlannerExplanation("Walking outdoors in calm weather.", "Walking outdoors in calm weather"))
    }

    @Test fun acceptsCompleteExplanationsInDifferentScripts() {
        for (reason in listOf(
            "Dry weather supports walking.",
            "Łagodny wiatr ułatwia spokojny spacer na zewnątrz.",
            "Слабый ветер делает прогулку более комфортной.",
            "微风让这段时间更适合舒适地散步。"
        )) {
            assertTrue(reason, isCompletePlannerExplanation(reason, "walking"))
        }
    }

    @Test fun aCompleteReplyUsesNoRepair() = runTest {
        val result = validatePlannerExplanations(
            "3|Dry weather supports comfortable walking.", listOf(3), "walking"
        ) { error("A complete explanation must use one generation") }
        assertEquals(listOf(ExplainedHour(3, "Dry weather supports comfortable walking.")), result)
    }

    @Test fun repairsOnlyIncompleteReasonsAndPreservesSelectionOrder() = runTest {
        var repairs = 0
        val accepted = "Calmer winds make walking more pleasant."
        val result = validatePlannerExplanations(
            "3|Walking\n5|$accepted\n7|Snow grains", listOf(3, 5, 7), "walking"
        ) { invalid ->
            repairs++
            assertEquals(listOf(3, 7), invalid.map { it.id })
            "7|Light snow calls for a shorter walk.\n3|Dry weather supports comfortable walking."
        }
        assertEquals(1, repairs)
        assertEquals(listOf(3, 5, 7), result.map { it.id })
        assertEquals(accepted, result[1].reason)
        assertEquals("Dry weather supports comfortable walking.", result[0].reason)
    }

    @Test fun anIncompleteRepairFailsAfterOneAttempt() = runTest {
        var repairs = 0
        assertFailsWith<IllegalArgumentException> {
            validatePlannerExplanations("3|Walking", listOf(3), "walking") {
                repairs++
                "3|Snow grains."
            }
        }
        assertEquals(1, repairs)
    }

    @Test fun aRepairCannotChangeOrDropSelectedHours() = runTest {
        for (reply in listOf(
            "4|Dry weather supports comfortable walking.",
            "3|Dry weather supports comfortable walking."
        )) {
            var repairs = 0
            assertFailsWith<IllegalArgumentException> {
                validatePlannerExplanations("3|Walking\n7|Snow grains", listOf(3, 4, 7), "walking") {
                    repairs++
                    reply
                }
            }
            assertEquals(1, repairs)
        }
    }
}
