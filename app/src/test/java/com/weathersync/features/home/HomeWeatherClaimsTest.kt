package com.weathersync.features.home

import com.weathersync.features.home.domain.AdviceWeather
import com.weathersync.features.home.domain.claimIssue
import org.junit.Assert.*
import org.junit.Test

class HomeWeatherClaimsTest {
    private val dry = AdviceWeather(2.6, 5.0, 3, 14)

    @Test fun unsupportedWeatherClaimsAreRejectedInThreeLanguages() {
        val claims = mapOf(
            "Bring an umbrella because it is raining." to "unreported_rain",
            "Weź parasol, ponieważ pada deszcz." to "unreported_rain",
            "Возьми зонт, потому что идёт дождь." to "unreported_rain",
            "Go outside because snow covers the town." to "unreported_snow",
            "Załóż buty, ponieważ pada śnieg." to "unreported_snow",
            "Надень сапоги, поскольку идёт снег." to "unreported_snow",
            "Stay inside because it is foggy." to "unreported_fog",
            "Zostań w domu, ponieważ jest mgła." to "unreported_fog",
            "Останься дома, поскольку стоит туман." to "unreported_fog",
            "Strong winds make this outing uncomfortable." to "unsupported_strong_wind",
            "Silny wiatr utrudnia spacer." to "unsupported_strong_wind",
            "Сильный ветер мешает прогулке." to "unsupported_strong_wind",
            "Wind gusts make walking difficult." to "unreported_gusts",
            "Porywy wiatru utrudniają spacer." to "unreported_gusts",
            "Порывы ветра мешают прогулке." to "unreported_gusts",
            "Lightning makes it unsafe to go outside." to "unreported_storm",
            "Trwa burza z piorunami." to "unreported_storm",
            "Сейчас на улице гроза." to "unreported_storm",
            "The roads are icy." to "unreported_surface_ice",
            "Drogi są oblodzone." to "unreported_surface_ice",
            "На дорогах гололёд." to "unreported_surface_ice"
        )
        for ((text, expected) in claims) assertEquals(text, expected, dry.claimIssue(text))
    }

    @Test fun freezingExtremeTemperatureAndForecastClaimsNeedEvidence() {
        for (text in listOf("The temperature is below freezing.", "Temperatura jest poniżej zera.", "Температура ниже нуля.")) {
            assertEquals(text, "false_below_freezing", dry.claimIssue(text))
            assertNull(dry.copy(celsius = -1.0).claimIssue(text))
        }
        for (text in listOf("It is extremely hot.", "Panuje upał.", "На улице сильная жара."))
            assertEquals(text, "unsupported_extreme_heat", dry.claimIssue(text))
        for (text in listOf("There is severe cold.", "Panuje siarczysty mróz.", "На улице сильный мороз."))
            assertEquals(text, "unsupported_extreme_cold", dry.claimIssue(text))
        for (text in listOf("Rain is expected later.", "Jutro będzie deszcz.", "Завтра будет дождь."))
            assertEquals(text, "unreported_forecast", dry.claimIssue(text))
    }

    @Test fun measuredNumbersAreAllowedAtTheReportedPrecisionButOtherNumbersAreRejected() {
        assertNull(dry.claimIssue("The air is 2.6 °C and wind is 5 km/h."))
        assertNull(dry.claimIssue("Temperatura wynosi 2,6 °C, wiatr 5,0 km/h."))
        assertNull(dry.claimIssue("Температура 2,6 °C, ветер 5 км/ч."))
        assertEquals("changed_measurement", dry.claimIssue("The air is 3 °C."))
        assertEquals("changed_measurement", dry.claimIssue("The wind is 50 km/h."))
        assertEquals("unverified_number", dry.claimIssue("Go outside at 15:00."))
        assertEquals("unverified_number", dry.claimIssue("Expect 10% rain."))
    }

    @Test fun precautionaryAdviceAndClothingWordsDoNotAssertUnreportedWeather() {
        for (text in listOf("Wear a warm coat.", "Bring a raincoat.", "Avoid overheating.",
            "Bring an umbrella in case of rain.", "Take shelter if it snows.", "Watch for icy paths.",
            "Weź parasol na wypadek deszczu.", "Возьми зонт на случай дождя."))
            assertNull(text, dry.claimIssue(text))
        assertNull(dry.claimIssue("A coat will keep you comfortable in the cold."))
        assertEquals("unreported_forecast", dry.claimIssue("It will rain in the afternoon."))
        assertEquals("unsupported_strong_wind", dry.claimIssue("Возьми зонт на случай дождя, потому что сильный ветер."))
        assertEquals("unsupported_strong_wind", dry.claimIssue("Bring an umbrella in case of rain because strong winds are reported."))
    }

    @Test fun forecastsAreDistinctFromConsequencesAndWindMustMatchTheObservation() {
        val drizzle = dry.copy(windKmh = 12.6, code = 61)
        assertNull(drizzle.claimIssue("Avoid walking in wet shoes because the slight rain will make your feet wet."))
        val storm = dry.copy(windKmh = 20.0, code = 95)
        assertEquals("unsupported_strong_wind", storm.claimIssue("Stay indoors — strong wind could upset your balance."))
        assertNull(storm.claimIssue("Exercise indoors — the building shields you from lightning."))
    }

    @Test fun actualReportedRainSnowAndFogAreAccepted() {
        assertNull(dry.copy(code = 61).claimIssue("Light rain makes a waterproof layer useful."))
        assertNull(dry.copy(code = 73).claimIssue("Moderate snowfall makes a warm coat useful."))
        assertNull(dry.copy(code = 45).claimIssue("The fog limits visibility."))
        assertNull(dry.copy(windKmh = 45.0).claimIssue("Strong winds make a sheltered route preferable."))
    }
}
