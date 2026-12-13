package com.weathersync.utils.ai

import com.weathersync.features.home.domain.WeatherUpdater
import org.junit.Assert.*
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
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

    @Test fun elapsedTimeRespectsClockChangesAndExplicitOffsets() {
        val warsaw = ZoneId.of("Europe/Warsaw")
        // 03:15 local, 45 real minutes after 01:30 local.
        val spring = WeatherUpdater(Clock.fixed(Instant.parse("2026-03-29T01:15:00Z"), warsaw), 60)
        assertTrue(spring.isLocalWeatherFresh("2026-03-29T01:30"))
        assertFalse(spring.isLocalWeatherFresh("2026-03-29T02:30"))
        val autumn = WeatherUpdater(Clock.fixed(Instant.parse("2026-10-25T02:15:00Z"), warsaw), 60)
        assertFalse(autumn.isLocalWeatherFresh("2026-10-25T02:30"))
        assertFalse(autumn.isLocalWeatherFresh("2026-10-25T02:30+02:00"))
        assertTrue(autumn.isLocalWeatherFresh("2026-10-25T02:30+01:00"))
        assertTrue(autumn.isLocalWeatherFresh("2026-10-25T01:30Z"))
    }
}
