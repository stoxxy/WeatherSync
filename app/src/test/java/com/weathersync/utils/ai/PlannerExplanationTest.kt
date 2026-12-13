package com.weathersync.utils.ai

import com.weathersync.features.activityPlanning.data.ForecastValue
import com.weathersync.features.activityPlanning.data.SingleForecast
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
}
