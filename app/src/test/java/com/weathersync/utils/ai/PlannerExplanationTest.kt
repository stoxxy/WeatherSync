package com.weathersync.utils.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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

    @Test fun onlySourceEventsCanBeCitedInAnyLanguage() {
        val starts = mapOf("10:00" to 0, "11:00" to 1)
        val evidence = mapOf(0 to "Overcast", 1 to "Fog")
        for (reason in listOf(
            "Fog makes distant landmarks harder to see.",
            "Mgła ogranicza widoczność podczas spaceru.",
            "Из-за тумана на прогулке хуже видны ориентиры."
        )) {
            fun parse(condition: String, start: String, relation: String) = planLines(
                """{"choices":[{"start":"$start","hours":1,"activity_relative_to_weather_event":"$relation","condition":"$condition","reason":"$reason"}]}""",
                starts, true, evidence
            )
            assertTrue(parse("Fog", "11:00", "during").endsWith(reason))
            assertTrue(parse("Fog", "10:00", "during").isEmpty())
            assertTrue(parse("Fog", "11:00", "after").isEmpty())
            assertTrue(parse("Heavy_rain", "11:00", "during").isEmpty())
            assertTrue(parse("Thunderstorm", "10:00", "before").isEmpty())
        }
    }
}
