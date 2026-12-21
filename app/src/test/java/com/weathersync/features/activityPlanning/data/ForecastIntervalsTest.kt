package com.weathersync.features.activityPlanning.data

import com.weathersync.features.activityPlanning.ForecastRepository
import com.weathersync.features.activityPlanning.domain.PlanConstraints
import com.weathersync.utils.ai.ForecastPlanner
import com.weathersync.utils.weather.Coordinates
import com.weathersync.features.settings.data.SelectedWeatherUnits
import com.weathersync.features.settings.data.WeatherUnit
import com.weathersync.utils.weather.WeatherLocation
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import kotlin.test.assertFailsWith

class ForecastIntervalsTest {
    private val start = LocalDateTime.parse("2026-12-14T16:00")

    private fun samples(count: Int, first: LocalDateTime = start, zone: String = "UTC") =
        OpenMeteoForecast(
            forecastUnits = ForecastUnits("iso8601", "°C", "%", "°C", "km/h", "%", "wmo code", "m", "hPa"),
            hourly = Hourly(
                time = List(count) { first.plusHours(it.toLong()).toString() },
                temp = List(count) { 6.0 - it },
                humidity = List(count) { 60.0 },
                apparentTemp = List(count) { 3.0 - it },
                windSpeed = List(count) { 8.0 + it },
                precipProb = List(count) { 10.0 },
                weatherCode = List(count) { 1 },
                visibility = List(count) { 10000.0 },
                pressure = List(count) { 1010.0 }
            ),
            displayZone = zone
        )

    @Test fun precipitationIsForTheIntervalEndingAtTheNextPoint() {
        val raw = samples(3)
        val result = raw.copy(hourly = raw.hourly.copy(
            precipProb = listOf(10.0, 80.0, 20.0), weatherCode = listOf(2, 61, 3)
        )).toForecast(2).forecast
        assertEquals(listOf("2026-12-14T16:00", "2026-12-14T17:00"), result.map { it.time.value })
        assertEquals(listOf(6.0, 5.0), result.map { it.temp.value })
        assertEquals(listOf(3.0, 2.0), result.map { it.apparentTemp.value })
        assertEquals(listOf(8.0, 9.0), result.map { it.windSpeed.value })
        assertEquals(listOf(80.0, 20.0), result.map { it.precipProb.value })
        assertEquals(listOf(61, 3), result.map { it.weatherCode.value })
        assertEquals(2, result.first().startSkyCode)
        assertFalse(result.first().conditionAtEnd)
        assertTrue(result.last().conditionAtEnd)
    }

    @Test fun fogAndCloudAreInstantaneousAndCacheIsNotShiftedTwice() {
        val raw = samples(4, start.withHour(22), "Europe/Warsaw")
        val wet = raw.copy(hourly = raw.hourly.copy(
            precipProb = listOf(5.0, 10.0, 20.0, 30.0), weatherCode = listOf(45, 2, 0, 95)
        ))
        val restored = Json.decodeFromString<OpenMeteoForecast>(Json.encodeToString(wet))
        assertEquals(wet.toForecast(2), restored.toForecast(2))
        val rows = restored.toForecast(2).forecast
        assertEquals(listOf(45, 2, 95), rows.map { it.weatherCode.value })
        assertEquals(listOf(10.0, 20.0, 30.0), rows.map { it.precipProb.value })
        assertEquals("2026-12-15T00:00", rows[1].time.value)
    }

    @Test fun missingClosingPointAndGapsDoNotInventAnInterval() {
        assertTrue(samples(1).toForecast(2).forecast.isEmpty())
        val raw = samples(4)
        val withGap = raw.copy(hourly = raw.hourly.copy(
            time = listOf("2026-12-14T16:00", "2026-12-14T18:00", "2026-12-14T19:00", "2026-12-14T20:00"),
            precipProb = listOf(10.0, 70.0, 20.0, null)
        )).toForecast(2).forecast
        assertEquals("2026-12-14T18:00", withGap.single().time.value)
        assertEquals(20.0, withGap.single().precipProb.value)
    }

    @Test fun incompleteColumnsOrRepeatedUtcTimestampsAreRejected() {
        val raw = samples(2)
        assertTrue(runCatching { raw.copy(hourly = raw.hourly.copy(temp = emptyList())).toForecast(2) }.isFailure)
        val duplicate = raw.hourly.copy(time = List(2) { start.toString() })
        assertTrue(runCatching { raw.copy(hourly = duplicate).toForecast(2) }.isFailure)
    }

    @Test fun bothHorizonsRequestTheClosingSampleStartingAtNextFullHour() {
        for (days in listOf(2, 7)) {
            val dates = ForecastDates.upcoming(days, Instant.parse("2026-12-14T15:15:12Z"))
            assertEquals("2026-12-14T16:00", dates.startDate)
            assertEquals(start.plusDays(days.toLong()).toString(), dates.endDate)
            val rows = samples(days * 24 + 1).toForecast(days).forecast
            assertEquals(days * 24, rows.size)
            assertEquals(start.plusDays(days.toLong()).minusHours(1).toString(), rows.last().time.value)
        }
    }

    @Test fun neitherSkippedNorAmbiguousLocalTimesAreOffered() {
        val spring = samples(5, LocalDateTime.parse("2026-03-28T23:00"), "Europe/Warsaw")
        val autumn = samples(6, LocalDateTime.parse("2026-10-24T22:00"), "Europe/Warsaw")
        assertEquals(listOf(0, 3, 4), spring.intervalRows().map { LocalDateTime.parse(it.time.value.toString()).hour })
        assertEquals(listOf(0, 3), autumn.intervalRows().map { LocalDateTime.parse(it.time.value.toString()).hour })
    }

    @Test fun calendarUsesLocalIntervalStartsAcrossSpringClockChange() = runTest {
        val now = LocalDateTime.parse("2026-03-28T23:30")
        val firstUtc = LocalDateTime.parse("2026-03-28T23:00")
        val week = samples(169, firstUtc, "Europe/Warsaw").toForecast(7)
        // The first local interval begins at midnight tomorrow. After the clock
        // change the final interval begins eight calendar dates after the request.
        val planner = ForecastPlanner("5 April", week, now, PlanConstraints(1))
        val resolved = planner.forRequest { q ->
            assertTrue(q.prompt.startsWith("Today is Saturday_2026-03-28. Calendar: Sunday_2026-03-29 "))
            val allowed = Regex(q.pattern)
            assertFalse(allowed.matches("Yes: Saturday_2026-03-28"))
            assertTrue(allowed.matches("Yes: Sunday_2026-04-05"))
            q.decode("Yes: Sunday_2026-04-05")
        }
        assertEquals(listOf(week.forecast.lastIndex), resolved.batches().flatten())
    }

    @Test fun gapsDoNotExtendTheElapsedHorizon() {
        val raw = samples(50)
        val values = raw.hourly.windSpeed.toMutableList().apply { this[1] = null }
        val rows = raw.copy(hourly = raw.hourly.copy(windSpeed = values)).toForecast(2).forecast
        assertEquals(47, rows.size)
        assertEquals(start.plusHours(47).toString(), rows.last().time.value)
    }

    private suspend fun fetch(
        raw: OpenMeteoForecast,
        wind: WeatherUnit.WindSpeed = WeatherUnit.WindSpeed.KMH,
        visibility: WeatherUnit.Visibility = WeatherUnit.Visibility.Kilometers
    ): OpenMeteoForecast {
        val engine = MockEngine { request ->
            assertEquals("api.open-meteo.com", request.url.host)
            assertEquals("GMT", request.url.parameters["timezone"])
            assertEquals("51.1", request.url.parameters["latitude"])
            assertEquals("17.0", request.url.parameters["longitude"])
            respond(Json.encodeToString(raw), headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        return try {
            val repository = ForecastRepository(engine, WeatherLocation { Coordinates("Wrocław", 51.1, 17.0) }) {
                SelectedWeatherUnits(WeatherUnit.Temperature.Celsius, wind, visibility)
            }
            repository.getHourlyForecast(ForecastDates(start.toString(), start.plusDays(2).toString(), 2))
        } finally {
            engine.close()
        }
    }

    @Test fun responseMetadataCannotRelabelUnconvertedValues() = runTest {
        val raw = samples(2)
        val units = raw.forecastUnits
        for (mismatch in listOf(units.copy(windSpeed = "m/s"), units.copy(apparentTemp = "°F"),
            units.copy(visibility = "km"), units.copy(precipProb = "mm"))) {
            assertFailsWith<IllegalArgumentException> { fetch(raw.copy(forecastUnits = mismatch)) }
        }
        val mph = fetch(raw.copy(forecastUnits = units.copy(windSpeed = "mp/h")), WeatherUnit.WindSpeed.MPH)
        assertEquals("mi/h", mph.forecastUnits.windSpeed)
        assertEquals(raw.hourly.windSpeed, mph.hourly.windSpeed)
    }

    @Test fun staleShiftedOrOffGridResponsesAreRejected() = runTest {
        assertFailsWith<IllegalArgumentException> { fetch(samples(2, start.minusHours(1))) }
        assertFailsWith<IllegalArgumentException> { fetch(samples(2, start.plusHours(48))) }
        assertFailsWith<IllegalArgumentException> { fetch(samples(2, start.plusMinutes(30))) }
        assertFailsWith<IllegalArgumentException> { fetch(samples(2).copy(utcOffsetSeconds = 3600)) }
    }

    @Test fun malformedColumnsAreRejectedBeforeTheSnapshotCanBeStored() = runTest {
        val raw = samples(3)
        assertFailsWith<IllegalArgumentException> { fetch(raw.copy(hourly = raw.hourly.copy(pressure = listOf(1010.0)))) }
        assertFailsWith<IllegalArgumentException> { fetch(raw.copy(hourly = raw.hourly.copy(weatherCode = emptyList()))) }
    }

    @Test fun shortVisibilityReadingsSurviveConversion() = runTest {
        val raw = samples(3)
        val fog = raw.copy(hourly = raw.hourly.copy(visibility = listOf(19.0, 25.0, null)))
        assertEquals(listOf(0.019, 0.025, null), fetch(fog).hourly.visibility)
        val miles = fetch(fog, visibility = WeatherUnit.Visibility.Miles)
        assertEquals(listOf(0.0118, 0.0155, null), miles.hourly.visibility)
    }
}
