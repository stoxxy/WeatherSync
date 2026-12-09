package com.weathersync.utils.ai

import com.weathersync.features.home.domain.WeatherUpdater
import org.junit.Assert.*
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class WeatherFreshnessTest {
    @Test fun onlyRecentPastObservationsAreFresh() {
        val clock = Clock.fixed(Instant.parse("2026-12-09T12:00:00Z"), ZoneOffset.UTC)
        val weather = WeatherUpdater(clock, 60)
        assertTrue(weather.isLocalWeatherFresh("2026-12-09T11:01"))
        assertFalse(weather.isLocalWeatherFresh("2026-12-09T11:00"))
        assertFalse(weather.isLocalWeatherFresh("2026-12-09T12:01"))
        assertFalse(weather.isLocalWeatherFresh("invalid"))
    }
}
