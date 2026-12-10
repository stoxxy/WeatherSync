package com.weathersync.features.home

import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.domain.AdviceProblem
import com.weathersync.features.home.domain.HomeAdviceContract
import com.weathersync.features.home.domain.InvalidHomeAdvice
import com.weathersync.features.home.domain.homeWeatherFacts
import kotlinx.serialization.json.*
import com.google.ai.edge.litertlm.ResponseFormat
import org.junit.Assert.*
import org.junit.Test
import kotlin.test.assertFailsWith

class HomeAdviceContractTest {
    private val weather = CurrentWeather(locality = "Wrocław", temp = 42.6, tempUnit = "°F",
        windSpeed = 13.1, windSpeedUnit = "km/h", weatherCode = 3)
    private val advice = Suggestions(
        recommendedActivities = listOf("Walk a sheltered loop to keep out of the breeze.", "Run errands on foot to keep warm."),
        unrecommendedActivities = listOf("Avoid a long open-air picnic in the cool air.", "Avoid exposed routes on a leisurely ride."),
        whatToBring = listOf("Bring a zip-up layer for stops.", "Wear a windbreaker on open streets.")
    )

    @Test fun equivalentUnitsGiveTheModelTheSameMeasuredConditions() {
        val expected = homeWeatherFacts(weather)
        assertTrue(expected.contains("Air: 5.9 °C"))
        assertTrue(expected.contains("Wind: 13.1 km/h (gentle breeze)"))
        assertTrue(expected.contains("Reported conditions: Overcast"))
        for (mph in listOf("mp/h", "mi/h", "mph")) {
            assertEquals(expected, homeWeatherFacts(weather.copy(temp = 5.9, tempUnit = "°C",
                windSpeed = 13.1 / 1.609344, windSpeedUnit = mph)))
        }
        assertEquals(expected, homeWeatherFacts(weather.copy(windSpeed = 13.1 / 3.6, windSpeedUnit = "m/s")))
    }

    @Test fun rejectsThreeTipResponsesFragmentsPositiveWarningsAndDuplicates() {
        val contract = HomeAdviceContract("en")
        contract.validate(advice)
        val invalid = listOf(
            advice.copy(recommendedActivities = advice.recommendedActivities.take(1)),
            advice.copy(recommendedActivities = listOf("The wind can be strong so make a", advice.recommendedActivities[1])),
            advice.copy(unrecommendedActivities = listOf("Go on an ice skating session!", advice.unrecommendedActivities[1]))
        )
        for (item in invalid) {
            assertEquals(AdviceProblem.INCOMPLETE, assertFailsWith<InvalidHomeAdvice> { contract.validate(item) }.problem)
        }
        assertEquals(AdviceProblem.CONFLICT, assertFailsWith<InvalidHomeAdvice> {
            contract.validate(advice.copy(whatToBring = List(2) { advice.whatToBring.first() }))
        }.problem)
    }

    @Test fun localizedWarningsAreCheckedAfterDecodingWithoutForcingTokensInsideStrings() {
        for ((language, opening) in mapOf("en" to "Avoid", "pl" to "Unikaj", "ru" to "Избегай")) {
            val contract = HomeAdviceContract(language)
            val properties = Json.parseToJsonElement(ResponseFormat.json(contract.schema()).schemaOrPattern)
                .jsonObject.getValue("properties").jsonObject
            for (field in properties.values) {
                val items = field.jsonObject.getValue("items").jsonObject
                assertEquals(mapOf("type" to JsonPrimitive("string")), items.toMap())
            }
            assertTrue(contract.instructions.contains(opening))
            val warnings = listOf("$opening " + "x".repeat(140) + ".", "$opening y.")
            contract.validate(advice.copy(unrecommendedActivities = warnings))
            assertEquals(AdviceProblem.INCOMPLETE, assertFailsWith<InvalidHomeAdvice> {
                contract.validate(advice.copy(unrecommendedActivities = listOf("Go skating!", warnings[1])))
            }.problem)
        }
    }
}
