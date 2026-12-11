package com.weathersync.utils.ai

import com.weathersync.features.activityPlanning.data.ForecastValue
import com.weathersync.features.activityPlanning.data.SingleForecast
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class WalkingForecastTest {
    private val now = LocalDateTime.parse("2026-12-11T14:00")
    private val times = (1L..48L).map(now::plusHours)

    private fun row(temp: Double = 3.0, chance: Double = 25.0, code: Int = 3, wind: Double = 9.4) =
        SingleForecast(
            time = ForecastValue(now.toString(), "iso8601"),
            temp = ForecastValue(temp, "°C"), humidity = ForecastValue(75.0, "%"),
            apparentTemp = ForecastValue(temp, "°C"), windSpeed = ForecastValue(wind, "km/h"),
            precipProb = ForecastValue(chance, "%"), weatherCode = ForecastValue(code, "WMO"),
            visibility = ForecastValue(10_000.0, "m"), pressure = ForecastValue(1010.0, "hPa")
        )

    @Test fun excludesDominatedSnowAndOvernightStartsBeforeCompaction() {
        val rows = times.indices.map { if ((it + 1) % 3 == 0) row() else row(1.0, 43.0, 77) }
        val walk = requireNotNull(WalkingForecast.create("walking", rows.indices.toList(), times, rows, 1))
        assertEquals(listOf(2, 5, 17, 20, 23, 26, 29, 41, 44, 47), walk.candidates)
        val compact = compactHours(walk.candidates, times, rows, budget = 5)
        assertTrue(compact.all { it in walk.candidates })
        assertEquals(5, compact.size)
    }

    @Test fun explicitEarlyStartAndLateWindowSurviveTheFilter() {
        val rows = times.map { row() }
        for (request in listOf(
            "A walk tomorrow at 05:00", "Spacer jutro o 05:00", "Прогулка завтра в 05:00",
            "A walk tomorrow evening", "spacer jutro po 19:00", "Прогулка завтра до 08:00"
        )) {
            val starts = requestedHours(request, now, times)
            assertTrue(starts.isNotEmpty())
            val walk = requireNotNull(WalkingForecast.create(request, starts, times, rows, 1))
            assertEquals(request, starts, walk.candidates)
            if ("05:00" in request) assertEquals(listOf(14), walk.candidates)
        }
    }

    @Test fun comparesAllHoursOfARequestedWalkAndRejectsStorms() {
        val rows = listOf(row(), row(code = 95), row(), row(1.0, 90.0, 61), row(), row())
        val walk = requireNotNull(WalkingForecast.create("A 2-hour walk", listOf(0, 2, 4), times, rows, 2))
        assertEquals(listOf(4), walk.candidates)
        val excluded = listOf(56, 57, 65, 66, 67, 75, 82, 86, 95, 96, 99).map { row(code = it) } +
            listOf(row(temp = 35.0), row(temp = -15.0), row(wind = 39.0), row(temp = 0.0, code = 61),
                row(code = 999), row().copy(temp = ForecastValue(10.0, "unknown")))
        for (hour in excluded) {
            val blocked = WalkingForecast.create("spacer przez 2 godziny", listOf(0),
                times, listOf(row(), hour), 2)
            assertTrue(requireNotNull(blocked).candidates.isEmpty())
        }
    }

    @Test fun equalWindowsRemainAvailableToTheModel() {
        val rows = List(3) { row() }
        val walk = requireNotNull(WalkingForecast.create("walk", listOf(0, 1, 0, 2), times, rows, 1))
        assertEquals(listOf(0, 1, 2), walk.candidates)
    }

    @Test fun respectsWeatherTradeoffsAndConvertsForecastUnits() {
        val calmWet = row(16.0, 40.0, 61, wind = 4.0)
        val breezyDry = row(15.0, 10.0, 1, wind = 16.0)
        val warmerButHot = row(34.0, 10.0, 1, wind = 20.0)
        val rows = listOf(calmWet, breezyDry, warmerButHot)
        val converted = rows.map {
            it.copy(
                temp = ForecastValue((it.temp.value as Double) * 1.8 + 32, "°F"),
                windSpeed = ForecastValue((it.windSpeed.value as Double) / 3.6, "m/s"),
                visibility = ForecastValue(10.0, "km")
            )
        }
        for (input in listOf(rows, converted)) {
            val walk = requireNotNull(WalkingForecast.create("walking", input.indices.toList(), times, input, 1))
            assertEquals(listOf(0, 1), walk.candidates)
        }
    }

    @Test fun specializedAndAmbiguousActivitiesStayWithGeneralSelector() {
        for (request in listOf("walking in snow", "walk in Oslo", "Photograph fog", "swimming",
            "spacer we mgle", "прогулка под дождём", "walking or cycling", "walking at night",
            "walking after 22:00 before 06:00", "walking tomorrow evening morning")) {
            assertNull(WalkingForecast.create(request, listOf(0), times, listOf(row()), 1))
        }
    }
}
