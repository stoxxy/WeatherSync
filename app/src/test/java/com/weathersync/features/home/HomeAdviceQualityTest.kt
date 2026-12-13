package com.weathersync.features.home

import com.weathersync.features.home.domain.AdviceWeather
import com.weathersync.features.home.domain.HomeAdviceContract
import com.weathersync.features.home.domain.HomeTip
import com.weathersync.features.home.domain.InvalidHomeAdvice
import com.weathersync.utils.ai.data.GenerationOptions
import com.weathersync.utils.ai.generateLocalHomeAdvice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import kotlin.test.assertFailsWith

class HomeAdviceQualityTest {
    private val snow = AdviceWeather(0.7, 6.2, 73, 16)
    private val rain = AdviceWeather(5.5, 12.6, 61, 16)
    private val storm = AdviceWeather(18.0, 20.0, 95, 14)
    private val warm = AdviceWeather(28.0, 5.0, 0, 14)

    @Test fun distinguishesRemovingProtectionFromGoingWithoutItInSnow() {
        for ((language, reversed, valid) in listOf(
            Triple("en", "Skip wearing a warm hat — the snow makes it very cold.",
                "Skip going without a hat — the air is cold."),
            Triple("en", "Avoid wearing hats or scarves as snow can be very cold.",
                "Avoid going without a hat because the air is cold."),
            Triple("pl", "Unikaj noszenia czapki, ponieważ na dworze jest zimno.",
                "Unikaj spaceru bez czapki, ponieważ na dworze jest zimno."),
            Triple("ru", "Избегай носить шапку, потому что на улице холодно.",
                "Избегай прогулок без шапки, потому что на улице холодно.")
        )) {
            val contract = HomeAdviceContract(language, snow)
            val bad = contract.reviewSentence(HomeTip.CAUTION_ONE, reversed, emptyMap())
            assertEquals("cold_protection_reversed", bad.issues[HomeTip.CAUTION_ONE])
            assertTrue(bad.accepted.isEmpty())
            assertTrue(contract.reviewSentence(HomeTip.CAUTION_ONE, valid, emptyMap()).issues.isEmpty())
        }
    }

    @Test fun rejectsGearInPlaceOfAnActivityParaphrasedRepeatsAndUnexplainedTips() {
        val contract = HomeAdviceContract("en", rain)
        fun issue(tip: HomeTip, text: String, previous: Map<HomeTip, String> = emptyMap()) =
            contract.reviewSentence(tip, text, previous).issues[tip]
        assertEquals("equipment_instead_of_activity", issue(HomeTip.OUTING, "Take an umbrella because there is slight rain."))
        assertEquals("duplicate", issue(HomeTip.EVERYDAY, "Try reading a novel because it is raining.",
            mapOf(HomeTip.OUTING to "Read a book indoors because the air is cold.")))
        assertEquals("missing_reason", issue(HomeTip.WEAR, "Wear a waterproof jacket and a wool scarf."))
        assertNull(issue(HomeTip.OUTING, "Try dancing indoors to stay dry in the rain."))
    }

    @Test fun checksStormExposureAndWarmClothingDirection() {
        val contract = HomeAdviceContract("en", storm)
        for (text in listOf("Go for a walk outside because the air is mild.",
            "Try an outdoor workout before moving indoors because thunder is possible.")) {
            assertTrue(contract.reviewSentence(HomeTip.OUTING, text, emptyMap()).accepted.isEmpty())
        }
        assertTrue(contract.reviewSentence(HomeTip.OUTING,
            "Do a stretching routine indoors to avoid exposure to lightning.", emptyMap()).issues.isEmpty())
        assertTrue(HomeAdviceContract("en", warm).reviewSentence(HomeTip.WEAR,
            "Wear a heavy coat because the weather is warm.", emptyMap()).accepted.isEmpty())
    }

    private val contract = HomeAdviceContract("en", rain)
    private val options = GenerationOptions(contract.instructions, "Air: 5.5 °C\nReported conditions: Slight rain",
        useStructuredOutput = true, maxOutputTokens = 384, language = "en", homeWeather = rain)
    private val generated = listOf(
        "Practice a dance routine indoors — it keeps you dry in the rain.",
        "Air your damp gear at home — it dries faster after the rain.",
        "Avoid long picnics — slight rain can soak your blanket.",
        "Avoid porous shoes — rain can soak your socks.",
        "Wear a waterproof jacket — it keeps your upper body dry.",
        "Bring a waterproof pouch — it protects your phone from rain."
    )

    private fun lines(start: Int, end: Int, first: String) =
        (start..end).joinToString("\n") { "${HomeTip.entries[it].key}: ${if (it == 0) first else generated[it]}" }

    @Test fun rejectedGearIsExcludedWithoutRewritingOrSubstitutingOtherTips() = runTest {
        val requests = mutableListOf<String>()
        val replay = mutableListOf<String>()
        val falseStart = "Take an umbrella — there is slight rain outside."
        val error = assertFailsWith<InvalidHomeAdvice> {
            generateLocalHomeAdvice(options.copy(replayOutput = replay::add)) { task, _, _, _ ->
                requests += task
                if (requests.size == 1) lines(0, 3, falseStart) else lines(4, 5, falseStart)
            }
        }
        val answer = error.accepted
        assertEquals(2, requests.size)
        assertEquals(generated.drop(1), answer.recommendedActivities + answer.unrecommendedActivities + answer.whatToBring)
        assertTrue(requests.none { task -> generated.any { task.contains(it) } })
        assertTrue(replay.any { it.contains(falseStart) })
        assertTrue(error.message!!.contains("equipment_instead_of_activity"))
    }

    @Test fun unsupportedWeatherIsRemovedEvenFromPartialResults() = runTest {
        val falseStart = "Stay indoors — strong winds make walking difficult."
        var index = 0
        val error = assertFailsWith<InvalidHomeAdvice> {
            generateLocalHomeAdvice(options) { _, _, _, _ ->
                if (++index == 1) lines(0, 3, falseStart) else lines(4, 5, falseStart)
            }
        }
        assertEquals(2, index)
        assertTrue(error.message!!.contains("unsupported_strong_wind"))
        assertEquals(generated.subList(1, 2), error.accepted.recommendedActivities)
        assertEquals(generated.takeLast(2), error.accepted.whatToBring)
    }
}
