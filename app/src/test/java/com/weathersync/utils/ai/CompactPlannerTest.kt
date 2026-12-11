package com.weathersync.utils.ai

import com.weathersync.features.activityPlanning.data.ForecastValue
import com.weathersync.features.activityPlanning.data.SingleForecast
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class CompactPlannerTest {
    private val now = LocalDateTime.parse("2026-12-07T00:00")
    private val times = (0L until 168).map(now::plusHours)
    private fun row(code: Int): SingleForecast {
        val value = ForecastValue(10.0, "")
        return SingleForecast(value, value, value, value, value, value, ForecastValue(code, ""), value, value)
    }

    @Test fun preservesOnlyFoggySundayHourAndEveryDay() {
        val fog = 6 * 24 + 8
        val rows = times.indices.map { row(if (it == fog) 45 else 0) }
        val weekly = compactHours(times.indices.toList(), times, rows)
        assertEquals(12, weekly.size)
        assertTrue(fog in weekly)
        assertEquals(7, weekly.map { times[it].toLocalDate() }.distinct().size)
        for (request in listOf("Photograph fog on Sunday morning", "Zdjęcia we mgle w niedzielę rano", "Снимать туман в воскресенье утром")) {
            val ids = compactHours(requestedHours(request, now, times), times, rows)
            assertTrue(fog in ids)
            assertTrue(ids.all { times[it].dayOfWeek.value == 7 && times[it].hour in 6..11 })
        }
    }

    @Test fun distinctWindSpikeSurvivesIdenticalWeatherCodes() {
        val rows = times.indices.map { row(0).copy(windSpeed = ForecastValue(if (it == 159) 80 else 10, "km/h")) }
        assertTrue(159 in compactHours(times.indices.toList(), times, rows))
    }

    @Test fun validatesReasonsAndDuration() {
        assertEquals(2, durationHours("A 2-hour walk tomorrow"))
        assertEquals(1, durationHours("Go for a walk in 2 hours"))
        assertEquals(1, durationHours("Spacer za 2 godziny"))
        assertEquals(1, durationHours("Начать через 2 часа"))
        assertEquals(3, durationHours("spacer przez 3 godziny"))
        assertEquals(2, durationHours("гулять 2 часа"))
        assertEquals(listOf(3, 5), parseExplainedHours(
            "3|Dry weather supports comfortable walking.\n5|Calmer winds make walking more pleasant.",
            listOf(3,5)
        ).map { it.id })
        listOf("3|", "4|dry", "3|dry\n3|wet", "just go", "3|dry\nnoise").forEach {
            assertTrue(runCatching { parseExplainedHours(it, listOf(3,5)) }.isFailure)
        }
    }

    @Test fun explicitPlanInterruptsHomeThenHomeCanFinish() = runTest {
        val priority = InferencePriority()
        val entered = CompletableDeferred<Unit>()
        val trace = mutableListOf<String>()
        val home = async {
            priority.home {
                if (entered.complete(Unit)) {
                    trace += "home started"
                    awaitCancellation()
                }
                trace += "home resumed"
            }
        }
        entered.await()
        priority.plan { trace += "planner" }
        home.await()
        assertEquals(listOf("home started", "planner", "home resumed"), trace)
    }
}
