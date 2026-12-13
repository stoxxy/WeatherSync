package com.weathersync.features.home

import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.domain.AdviceProblem
import com.weathersync.features.home.domain.AdviceWeather
import com.weathersync.features.home.domain.HomeAdviceContract
import com.weathersync.features.home.domain.HomeTip
import com.weathersync.features.home.domain.InvalidHomeAdvice
import com.weathersync.features.home.domain.homeWeatherFacts
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
        assertEquals("Air: 5.9 °C\nWind: 13.1 km/h (gentle breeze)\nReported conditions: Overcast", expected)
        for (mph in listOf("mp/h", "mi/h", "mph")) {
            assertEquals(expected, homeWeatherFacts(weather.copy(temp = 5.9, tempUnit = "°C",
                windSpeed = 13.1 / 1.609344, windSpeedUnit = mph)))
        }
        assertEquals(expected, homeWeatherFacts(weather.copy(windSpeed = 13.1 / 3.6, windSpeedUnit = "m/s")))
    }

    @Test fun eachPromptAsksForOriginalProseAndTargetsTheMeasuredConditions() {
        val rain = HomeAdviceContract("en", AdviceWeather.from(weather.copy(weatherCode = 61)))
        val clear = HomeAdviceContract("en", AdviceWeather.from(weather.copy(weatherCode = 0, temp = 82.4)))
        val storm = HomeAdviceContract("en", AdviceWeather.from(weather.copy(weatherCode = 95)))
        for (profile in listOf(rain, clear, storm)) {
            val tasks = HomeTip.entries.map { profile.instructionsFor(listOf(it)) }
            assertEquals(6, tasks.toSet().size)
            assertTrue(tasks.all { it.contains("sentence") && it.contains("why") })
            assertTrue(tasks.none { it.contains("Read a book") || it.contains("Wrocław") })
        }
        assertTrue(rain.instructionsFor(listOf(HomeTip.WEAR)).contains("water-resistant"))
        assertTrue(clear.instructionsFor(listOf(HomeTip.WEAR)).contains("breathable"))
        assertTrue(storm.instructionsFor(listOf(HomeTip.OUTING)).contains("indoors"))
        assertNotEquals(clear.instructionsFor(listOf(HomeTip.EVERYDAY)), rain.instructionsFor(listOf(HomeTip.EVERYDAY)))
    }

    @Test fun weatherGuidesExposureWhileTheModelChoosesTheTask() {
        val profile = AdviceWeather.from(weather)
        val day = HomeAdviceContract("en", profile.copy(hour = 12))
        val evening = HomeAdviceContract("en", profile.copy(hour = 23))
        val roles = listOf(HomeTip.OUTING, HomeTip.EVERYDAY)
        assertFalse(day.instructionsFor(roles).contains("food preparation"))
        assertTrue(evening.instructionsFor(roles).contains("late hour"))
        assertTrue(HomeAdviceContract("es-MX").instructionsFor(roles).contains("Spanish"))
        val regional = HomeAdviceContract("en-GB", profile)
        val bad = regional.reviewSentence(HomeTip.CAUTION_ONE,
            "Go jogging — it will warm you up quickly.", emptyMap())
        assertEquals("warning_wording", bad.issues[HomeTip.CAUTION_ONE])
    }

    @Test fun shortLabelsFragmentsAndPositiveWarningsAreRejected() {
        val contract = HomeAdviceContract("en")
        val invalid = listOf(
            HomeTip.WEAR to "A warm coat.",
            HomeTip.OUTING to "The cold air means you should",
            HomeTip.CAUTION_ONE to "Go skating because the weather outside is quite cold.",
            HomeTip.CAUTION_ONE to "Don't forget to go skating because it is cold.",
            HomeTip.OUTING to "Avoid staying outside because the air is very cold.",
            HomeTip.CAUTION_TWO to "Avoid — The air outside is cool and quite breezy."
        )
        for ((tip, text) in invalid) {
            val review = contract.reviewSentence(tip, text, emptyMap())
            assertEquals(setOf(tip), review.issues.keys)
            assertTrue(review.accepted.isEmpty())
        }
    }

    @Test fun completeSixAndSevenWordTipsAreNotRejectedAsBareLabels() {
        val contract = HomeAdviceContract("en")
        val tips = listOf(
            HomeTip.OUTING to "Go outside to enjoy the moderate snowfall.",
            HomeTip.WEAR to "Wear warm layers in freezing weather.",
            HomeTip.BRING to "Bring an umbrella for the rain."
        )
        for ((tip, text) in tips) {
            val review = contract.reviewSentence(tip, text, emptyMap())
            assertTrue(review.issues.isEmpty())
            assertEquals(mapOf(tip to text), review.accepted)
        }
    }

    @Test fun bareLabelsBelowSixWordsStillRequireMoreDetail() {
        val contract = HomeAdviceContract("en")
        val labels = listOf(
            HomeTip.WEAR to "A warm coat.",
            HomeTip.WEAR to "Wear a warm coat.",
            HomeTip.WEAR to "Wear a warm winter coat.",
            HomeTip.BRING to "Bring a warm scarf.",
            HomeTip.CAUTION_ONE to "Avoid light clothes."
        )
        for ((tip, text) in labels) {
            val review = contract.reviewSentence(tip, text, emptyMap())
            assertEquals(mapOf(tip to "tip_too_short"), review.issues)
            assertTrue(review.accepted.isEmpty())
        }
    }

    @Test fun aRepeatedSentenceCannotFillAnotherRole() {
        val text = "Take a short walk because the air is cool and breezy."
        val review = HomeAdviceContract("en").reviewSentence(HomeTip.EVERYDAY, text, mapOf(HomeTip.OUTING to text))
        assertEquals(mapOf(HomeTip.EVERYDAY to "duplicate"), review.issues)
        assertEquals(mapOf(HomeTip.OUTING to text), review.accepted)
    }

    @Test fun localizedWarningsAndUnspacedSentencesRemainSupported() {
        for ((language, opening) in mapOf("en" to "Avoid", "pl" to "Unikaj", "ru" to "Избегай")) {
            val contract = HomeAdviceContract(language)
            assertTrue(contract.instructionsFor(listOf(HomeTip.CAUTION_ONE)).contains("Start with $opening."))
            val text = "$opening a long open-air picnic because the air is cool."
            assertTrue(contract.reviewSentence(HomeTip.CAUTION_ONE, text, emptyMap()).issues.isEmpty())
        }
        val text = "穿上保暖的外套，因为室外的气温很低所以需要保持身体温暖。"
        assertTrue(HomeAdviceContract("zh").reviewSentence(HomeTip.WEAR, text, emptyMap()).issues.isEmpty())
    }

    @Test fun legacyRepliesRemainReadableAndCheckTheirOriginalShape() {
        val contract = HomeAdviceContract("en")
        assertEquals(advice, contract.decode(Json.encodeToString(advice)))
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
}
