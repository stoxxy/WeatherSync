package com.weathersync.utils.ai

import com.weathersync.features.activityPlanning.data.ForecastValue
import com.weathersync.features.activityPlanning.data.SingleForecast
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import kotlin.test.assertFailsWith

class PlannerExplanationTest {
    @Test fun rejectsActivityWeatherAndInstructionLabels() {
        for (reason in listOf(
            "Walking", "Walking.", "Uncharacteristically.", "Snow grains", "Snow grains.",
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
        val result = explainSelectedForecastHours(listOf(3, 7), "walking") { id, repairing ->
            calls += id to repairing
            if (repairing) "Dry weather supports comfortable walking." else "Walking"
        }
        assertEquals(listOf(3 to false, 3 to true, 7 to false), calls)
        assertEquals(listOf(3), result.map { it.id })
    }

    private fun forecast(code: Int = 0, visibility: Double = 10.0, wind: Double = 2.0) =
        SingleForecast(
            time = ForecastValue("2026-12-11T12:00", "iso8601"),
            temp = ForecastValue(5.0, "°C"), humidity = ForecastValue(60.0, "%"),
            apparentTemp = ForecastValue(5.0, "°C"), windSpeed = ForecastValue(wind, "m/s"),
            precipProb = ForecastValue(10.0, "%"), weatherCode = ForecastValue(code, "WMO"),
            visibility = ForecastValue(visibility, "km"), pressure = ForecastValue(1010.0, "hPa")
        )

    @Test fun checksTheEntireWindowForEvidenceOfWeatherClaims() {
        val clear = PlannerConditions(listOf(forecast(), forecast(code = 3)))
        val fog = PlannerConditions(listOf(forecast(), forecast(code = 45, visibility = 0.3)))
        for (claim in listOf(
            "Reduced visibility makes walking harder.",
            "Clouds limit your visibility on the trail.",
            "Poor visibility can make cycling difficult.",
            "Visibility will be reduced during your walk.",
            "Visibility decreases while you walk.",
            "Mgła utrudnia spacer po parku.",
            "Ograniczona widoczność utrudnia jazdę rowerem.",
            "Плохая видимость затрудняет прогулку по тропе."
        )) {
            assertFalse(claim, clear.supports(claim))
            assertTrue(claim, fog.supports(claim))
        }
        val fogThenRain = PlannerConditions(listOf(forecast(code = 61).copy(startSkyCode = 45)))
        assertTrue(fogThenRain.supports("Fog limits visibility when walking."))
        assertFalse(clear.supports("Fog limits visibility when walking."))
        assertTrue(clear.supports("Good visibility helps you follow the path."))
        assertFalse(clear.supports("Strong winds can slow a cyclist."))
        assertFalse(clear.supports("Snow makes the trail slippery."))
        assertFalse(clear.supports("Снег мешает ходить по дорожкам."))
        assertFalse(clear.supports("Śnieg może utrudniać spacer."))
        assertFalse(clear.supports("Thunderstorms make a walk unsuitable."))
        val snowy = PlannerConditions(listOf(forecast(), forecast(code = 73, wind = 12.0)))
        assertTrue(snowy.supports("Snow and strong winds could slow your walk."))
    }

    @Test fun rejectsUnsupportedComparisonsAndContradictoryConditionsWithoutBanningClothing() {
        val cold = PlannerConditions(listOf(forecast().copy(temp = ForecastValue(40.0, "°F"))))
        assertTrue(cold.supports("A warm layer helps in the cold air."))
        assertTrue(cold.supports("A low chance of rain helps keep you dry."))
        for (reason in listOf(
            "Warm weather makes your walk comfortable.",
            "With less rain, cycling should be easier.",
            "A lower chance of precipitation makes walking more pleasant.",
            "A high risk of rain makes an umbrella useful.",
            "Heavy rain will make walking difficult."
        )) assertFalse(reason, cold.supports(reason))
        val warmRain = PlannerConditions(listOf(forecast(code = 65).copy(temp = ForecastValue(28.0, "°C"))))
        assertTrue(warmRain.supports("Heavy rain will make walking difficult."))
        assertFalse(warmRain.supports("Cold air makes walking less pleasant."))
    }

    @Test fun generatedReasonsUseDifferentTopicsAndOneRepairForDuplicates() = runTest {
        val window = PlannerConditions(listOf(forecast()))
        val legacy = LegacyExplanationPrompt(listOf(forecast()))
        assertEquals(3, (0..2).map { legacy.instructions(it, false) }.distinct().size)
        assertNotEquals(legacy.instructions(0, false), legacy.instructions(0, true))
        val calls = mutableListOf<Pair<Int, Boolean>>()
        val first = "Cool air can make stops chilly."
        val second = "Light winds make cycling easier."
        val results = explainSelectedForecastHours(listOf(2, 2, 4, 5), "cycling",
            supported = { _, reason -> window.supports(reason) }
        ) { id, repairing ->
            calls += id to repairing
            when {
                id == 2 -> first
                repairing -> second
                id == 4 -> "COOL air can make stops chilly!"
                else -> second
            }
        }
        assertEquals(listOf(2 to false, 4 to false, 4 to true, 5 to false), calls)
        assertEquals(listOf(ExplainedHour(2, first), ExplainedHour(4, second)), results)
    }

    @Test fun skipsAnUnsupportedRepairAndKeepsTheNextGeneratedReason() = runTest {
        val clear = PlannerConditions(listOf(forecast()))
        val generated = "Cool air suits a brisk walk."
        val results = explainSelectedForecastHours(listOf(0, 1), "walking",
            supported = { _, reason -> clear.supports(reason) }
        ) { id, repairing ->
            when {
                id == 1 -> generated
                repairing -> "Heavy fog makes walking challenging."
                else -> "Reduced visibility makes walking challenging."
            }
        }
        assertEquals(listOf(ExplainedHour(1, generated)), results)
    }
}
