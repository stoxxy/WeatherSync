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

    @Test fun numericalMeasurementsAndInventedDurationsStayOutOfTheExplanation() {
        for (reason in listOf(
            "The forecast window of 1 day makes walking challenging.",
            "The temperature of 1.0°C makes walking chilly.",
            "There is a 43.0% chance of snow grains.",
            "Spacer przy 3°C wymaga ciepłego ubrania.",
            "Для прогулки при ３°C нужна тёплая одежда."
        )) {
            assertFalse(reason, isCompletePlannerExplanation(reason, "walking"))
        }
        assertTrue(isCompletePlannerExplanation("Cool air calls for warm clothing while walking.", "walking"))
    }

    @Test fun aCompleteReplyUsesNoRepair() = runTest {
        var calls = 0
        val result = explainSelectedForecastHours(listOf(3), "walking") { id, repairing ->
            assertEquals(3, id)
            assertFalse(repairing)
            calls++
            "Dry weather supports comfortable walking."
        }
        assertEquals(listOf(ExplainedHour(3, "Dry weather supports comfortable walking.")), result)
        assertEquals(1, calls)
    }

    @Test fun explainsEachWindowSeparatelyAndRepairsOnlyTheIncompleteReason() = runTest {
        val calls = mutableListOf<Pair<Int, Boolean>>()
        val reasons = mapOf(
            3 to "Dry weather supports comfortable walking.",
            5 to "Calmer winds make walking more pleasant.",
            7 to "Light snow calls for a shorter walk."
        )
        val result = explainSelectedForecastHours(listOf(3, 5, 7), "walking") { id, repairing ->
            calls += id to repairing
            if (id == 5 && !repairing) "Walking" else reasons.getValue(id)
        }
        assertEquals(listOf(3 to false, 5 to false, 5 to true, 7 to false), calls)
        assertEquals(listOf(3, 5, 7), result.map { it.id })
        assertEquals(reasons.values.toList(), result.map { it.reason })
    }

    @Test fun anIncompleteRepairFailsAfterOneAttempt() = runTest {
        var repairs = 0
        assertFailsWith<IllegalArgumentException> {
            explainSelectedForecastHours(listOf(3), "walking") { _, repairing ->
                if (repairing) repairs++
                "Snow grains."
            }
        }
        assertEquals(1, repairs)
    }

    @Test fun aNumericalExplanationUsesTheSameSingleRepair() = runTest {
        val calls = mutableListOf<Boolean>()
        val result = explainSelectedForecastHours(listOf(3), "walking") { _, repairing ->
            calls += repairing
            if (repairing) "Light snow can make walking less comfortable."
            else "The forecast window of 1 day makes walking challenging."
        }
        assertEquals(listOf(false, true), calls)
        assertEquals("Light snow can make walking less comfortable.", result.single().reason)
    }

    @Test fun onlyOneExplanationRepairIsAllowedAcrossTheWholeRequest() = runTest {
        val calls = mutableListOf<Pair<Int, Boolean>>()
        assertFailsWith<IllegalArgumentException> {
            explainSelectedForecastHours(listOf(3, 7), "walking") { id, repairing ->
                calls += id to repairing
                if (repairing) "Dry weather supports comfortable walking." else "Walking"
            }
        }
        assertEquals(listOf(3 to false, 3 to true, 7 to false), calls)
    }
}
