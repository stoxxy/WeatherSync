package com.weathersync.features.home

import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.domain.AdviceProblem
import com.weathersync.features.home.domain.HomeAdviceContract
import com.weathersync.features.home.domain.HomeTip
import com.weathersync.features.home.domain.InvalidHomeAdvice
import com.weathersync.features.home.domain.homeWeatherFacts
import kotlinx.serialization.json.*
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
        assertFalse(expected.contains(weather.locality))
        assertTrue(expected.contains("Unknown: road/path surfaces, ice, gusts, UV intensity and later weather."))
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

    @Test fun localizedWarningsAreCheckedAfterDecoding() {
        for ((language, opening) in mapOf("en" to "Avoid", "pl" to "Unikaj", "ru" to "Избегай")) {
            val contract = HomeAdviceContract(language)
            assertTrue(contract.instructions.contains(opening))
            val warnings = listOf("$opening a long stop outdoors in cool air.", "$opening an exposed route in the breeze.")
            contract.validate(advice.copy(unrecommendedActivities = warnings))
            assertEquals(AdviceProblem.INCOMPLETE, assertFailsWith<InvalidHomeAdvice> {
                contract.validate(advice.copy(unrecommendedActivities = listOf("Go skating!", warnings[1])))
            }.problem)
        }
    }

    @Test fun repairsKeepTheSameLimitsOnUnmeasuredWeather() {
        val contract = HomeAdviceContract("en")
        val review = contract.review(roleJson(wear = "{}"))
        val repair = contract.repairInstructions(review)
        val constraint = "Unknown measurements are unavailable. Do not infer road or path surfaces, ice, gusts, UV intensity or later weather from temperature or sky conditions."
        assertTrue(contract.instructions.contains(constraint))
        assertTrue(repair.contains(constraint))
        assertTrue(repair.contains("wear: a garment to wear"))
        assertFalse(repair.contains("outing:"))
    }

    @Test fun namedRolesKeepActionsAndReasonsTogetherInTheOriginalLists() {
        val review = HomeAdviceContract("en").review(roleJson())
        assertTrue(review.issues.isEmpty())
        val actual = review.requireComplete()
        assertEquals("Walk a short sheltered route — The air is cool and breezy.", actual.recommendedActivities[0])
        assertEquals("Avoid a long open-air picnic — The air is cool and breezy.", actual.unrecommendedActivities[0])
        assertEquals("Wear a warm coat — The air is cool and breezy.", actual.whatToBring[0])
        assertEquals(listOf(2, 2, 2), listOf(actual.recommendedActivities.size,
            actual.unrecommendedActivities.size, actual.whatToBring.size))
    }

    @Test fun missingBlankFragmentAndNonTextReasonsCannotBecomeAcceptedTips() {
        val invalidParts = listOf(
            """{"action":"Wear a warm coat"}""" to "field_shape",
            """{"action":"Wear a warm coat","reason":""}""" to "reason_empty",
            """{"action":"Wear a warm coat","reason":"Overcast."}""" to "reason_explanation_too_short",
            """{"action":"Wear a warm coat","reason":"A warm coat."}""" to "reason_explanation_too_short",
            """{"action":"Wear a warm coat","reason":"The cold air means you should"}""" to "reason_sentence_ending",
            """{"action":"Wear a warm coat","reason":false}""" to "reason_empty",
            """{"action":"Wear a warm coat","reason":["The air is cold."]}""" to "reason_empty",
            """{"action":"Wear a warm coat","reason":"Wear a warm coat."}""" to "reason_repeats_action",
            """["Wear a warm coat","The air is cold."]""" to "field_shape"
        )
        for ((value, issue) in invalidParts) {
            val review = HomeAdviceContract("en").review(roleJson(wear = value))
            assertEquals(mapOf(HomeTip.WEAR to issue), review.issues)
            assertEquals(5, review.accepted.size)
            val failure = assertFailsWith<InvalidHomeAdvice> { review.requireComplete() }
            assertEquals(listOf("Bring a hat — The air is cool and breezy."), failure.accepted.whatToBring)
        }
    }

    @Test fun anotherReasonDoesNotMakeARepeatedActionAnotherIdea() {
        val duplicate = """{"action":"Walk a short sheltered route","reason":"A different explanation accompanies the same action."}"""
        val raw = Json.parseToJsonElement(roleJson()).jsonObject.toMutableMap().apply {
            put("everyday", Json.parseToJsonElement(duplicate))
        }
        assertEquals("duplicate", HomeAdviceContract("en").review(JsonObject(raw).toString()).issues[HomeTip.EVERYDAY])
    }

    @Test fun aWeatherReasonCannotSupplyTheMissingActivityInABareWarning() {
        for (opening in listOf("Avoid", "Skip", "Do not", "Don't")) {
            val fields = Json.parseToJsonElement(roleJson()).jsonObject.toMutableMap().apply {
                put("caution1", buildJsonObject {
                    put("action", opening)
                    put("reason", "The air is cool and breezy.")
                })
            }
            val review = HomeAdviceContract("en").review(JsonObject(fields).toString())
            assertEquals(mapOf(HomeTip.CAUTION_ONE to "empty"), review.issues)
            assertEquals(5, review.accepted.size)
        }
    }

    @Test fun aWeatherExplanationCanUseCjkTextWithoutSpaces() {
        val parts = """{"action":"穿上保暖的外套","reason":"室外的气温很低所以需要保暖。"}"""
        val review = HomeAdviceContract("zh").review(roleJson(wear = parts))
        assertTrue(review.issues.isEmpty())
        assertTrue(review.requireComplete().whatToBring.first().contains("室外的气温很低所以需要保暖。"))
    }

    @Test fun legacyArrayRepliesAreReadableWhileNewNativeRepliesRequireSeparateReasons() {
        val raw = buildJsonObject {
            put("recommendedActivities", JsonArray(advice.recommendedActivities.map(::JsonPrimitive)))
            put("unrecommendedActivities", JsonArray(advice.unrecommendedActivities.map(::JsonPrimitive)))
            put("whatToBring", JsonArray(advice.whatToBring.map(::JsonPrimitive)))
        }.toString()
        val contract = HomeAdviceContract("en")
        assertEquals(advice, contract.decode(raw))
        assertEquals(HomeTip.entries.toSet(), contract.review(raw).issues.keys)
    }

    private fun roleJson(wear: String? = null): String {
        val actions = mapOf("outing" to "Walk a short sheltered route", "everyday" to "Run errands on foot",
            "caution1" to "Avoid a long open-air picnic", "caution2" to "Skip an exposed cycling route",
            "wear" to "Wear a warm coat", "bring" to "Bring a hat")
        return buildJsonObject {
            for ((role, action) in actions) {
                put(role, if (role == "wear" && wear != null) Json.parseToJsonElement(wear) else buildJsonObject {
                    put("action", action)
                    put("reason", "The air is cool and breezy.")
                })
            }
        }.toString()
    }
}
