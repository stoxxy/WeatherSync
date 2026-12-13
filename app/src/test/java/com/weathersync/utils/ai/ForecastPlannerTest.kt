package com.weathersync.utils.ai

import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.features.activityPlanning.data.ForecastValue
import com.weathersync.features.activityPlanning.data.SingleForecast
import com.weathersync.features.activityPlanning.domain.PlanConstraints
import com.weathersync.features.activityPlanning.domain.PlanProgress
import com.weathersync.features.activityPlanning.domain.PlanProgressObserver
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import kotlin.test.assertFailsWith

class ForecastPlannerTest {
    private val start = LocalDateTime.parse("2026-12-14T00:00")
    private val now = start.minusMinutes(30)
    private val reason = "The gentle breeze makes cycling comfortable."
    private val request = "Cycling for 2 hours, wind below 10 km/h throughout."

    private fun row(i: Int, speed: Double = 8.0, unit: String = "km/h", feels: Double = 11.0) =
        SingleForecast(
            ForecastValue(start.plusHours(i.toLong()).toString(), "iso8601"),
            ForecastValue(12.0, "°C"), ForecastValue(60.0, "%"), ForecastValue(feels, "°C"),
            ForecastValue(speed, unit), ForecastValue(10.0, "%"), ForecastValue(3, "wmo code"),
            ForecastValue(10000.0, "m"), ForecastValue(1010.0, "hPa")
        )

    private fun planner(rows: List<SingleForecast>, limits: PlanConstraints = PlanConstraints(),
                        text: String = request) = ForecastPlanner(
        text, Forecast(rows, if (rows.size > 48) 7 else 2, "Wrocław, Poland"), now, limits)

    @Test fun onlyFeasiblePairReachesModelAtAll214Offsets() = runTest {
        var count = 0
        for (size in listOf(48, 168)) for (k in 0 until size - 1) {
            val rows = List(size) { i -> row(i, if (i in k..k + 1) 8.0 else 20.0) }
            val typed = planner(rows, PlanConstraints(2, 10.0))
            val all = planner(rows)
            // Free text does not authorize deleting inconvenient hours. Model quality
            // is measured independently. Here we only inspect its full candidate set.
            assertEquals((0 until size - 1).toList(), all.batches().flatten())
            var calls = 0
            val result = typed.generate(typed.batches(), true, { now }) { query ->
                calls++
                assertTrue(query.final)
                assertEquals(listOf(k), query.starts)
                assertTrue(query.prompt.contains("8,10,Overcast"))
                assertFalse(query.prompt.contains("20,10,Overcast"))
                "$k/2: $reason".also { assertTrue(Regex(query.pattern).matches(it)) }
            }
            assertEquals(1, calls)
            assertTrue(result.text.endsWith(reason))
            assertEquals(start.plusHours(k.toLong()), result.firstStart)
            count++
        }
        assertEquals(214, count)
    }

    @Test fun limitsApplyToEveryHourAndUseConvertedUnits() {
        val limits = PlanConstraints(2, 10.0)
        val calm = row(0, 2.0, "m/s")
        assertFailsWith<NoForecastWindow> { planner(listOf(calm, row(1, 3.0, "m/s")), limits) }
        assertFailsWith<NoForecastWindow> { planner(listOf(row(0), row(1, 10.0)), limits) }
        assertFailsWith<NoForecastWindow> { planner(listOf(row(0), row(2)), limits) }
        assertFailsWith<NoForecastWindow> { planner(listOf(row(0), row(1, Double.NaN)), limits) }
        assertFailsWith<NoForecastWindow> { planner(listOf(row(0)), limits) }
        assertEquals(listOf(0), planner(listOf(calm, row(1, 2.5, "m/s")), limits, "自転車").batches().single())
    }

    @Test fun orderAndApparentTemperatureSurviveCompression() = runTest {
        suspend fun input(rows: List<SingleForecast>): String {
            val planner = planner(rows, PlanConstraints(2), "Cycling, lighter wind first")
            var prompt = ""
            val result = planner.generate(planner.batches(), true, { now }) {
                prompt = it.prompt
                "0/2: The breeze affects your effort when cycling."
            }
            assertTrue(result.text.contains("8.0–20.0 km/h"))
            return prompt
        }
        val original = input(listOf(row(0), row(1, 20.0)))
        assertNotEquals(original, input(listOf(row(0, 20.0), row(1))))
        assertNotEquals(original, input(listOf(row(0, feels = 6.0), row(1, 20.0))))
    }

    @Test fun unrecognizedLanguageCanReturnDurationWithoutInterpreterCall() = runTest {
        val p = planner(List(4) { row(it) }, text = "Paseo en bicicleta durante 2 horas")
        var calls = 0
        val answer = p.generate(p.batches(), true, { now }) { query ->
            calls++
            assertTrue(query.prompt.contains("durante 2 horas"))
            "0/2: El viento suave facilita el paseo en bicicleta."
        }
        assertEquals(1, calls)
        assertTrue(answer.text.contains("00:00 – 2026-12-14 02:00"))
    }

    @Test fun incompleteDurationAndInvalidActivityAreDifferentFailures() = runTest {
        val p = planner(List(3) { row(it) }, text = "Paseo en bicicleta durante 2 horas")
        assertFailsWith<ConfirmPlanDuration> { p.generate(p.batches(), true, { now }) { "2/2: $reason" } }
        assertFailsWith<InvalidPlannerActivity> { p.generate(p.batches(), true, { now }) { "INVALID" } }
    }

    @Test fun rejectsInventedPastIncompleteAndUnverifiedChoices() = runTest {
        val p = planner(List(3) { row(it) }, PlanConstraints(2, 10.0))
        for (raw in listOf("0/1: $reason", "2/2: $reason", "9/2: $reason", "0/2: Cold",
            "NONE", "0/2: A thunderstorm makes riding a poor choice.")) {
            assertFailsWith<NoModelSuggestion> { p.generate(p.batches(), true, { now }) { raw } }
        }
        assertFailsWith<NoModelSuggestion> {
            p.generate(p.batches(), true, { start.plusMinutes(1) }) { "0/2: $reason" }
        }
    }

    @Test fun twoDaysVaryingOnlyInOneColumnFitWithoutASecondCall() = runTest {
        val p = planner(List(48) { row(it, feels = it / 10.0) }, PlanConstraints(2), "cycling")
        assertEquals((0..46).toList(), p.batches().single())
        p.generate(p.batches(), true, { now }) {
            assertTrue(it.final)
            val values = it.prompt.substringBefore("Allowed starts:").lines().filter { line -> line.firstOrNull()?.isDigit() == true }
            val expected = (0..47).chunked(8).map { group ->
                "${group.first()}-${group.last()}: " + group.joinToString(",") { id ->
                    (id / 10.0).toString().removeSuffix(".0")
                }
            }
            assertEquals(expected, values)
            assertTrue(it.prompt.contains("wind km/h=8"))
            "0/2: $reason"
        }
    }

    @Test fun allStartsAcrossWeeklyBatchesHaveTheirLastHour() = runTest {
        val rows = List(168) { row(it, feels = it / 10.0) }
        val p = planner(rows, PlanConstraints(2), "cycling")
        val batches = p.batches()
        assertTrue(batches.size > 1)
        assertEquals((0..166).toList(), batches.flatten())
        var seen = 0
        val result = p.generate(batches, true, { now }) { query ->
            if (seen < batches.size) {
                val last = batches[seen++].last()
                val value = ((last + 1) / 10.0).toString().removeSuffix(".0")
                val finalRow = query.prompt.substringBefore("Allowed starts:").trimEnd().substringAfterLast('\n')
                if (query.starts.size + 1 >= 4) {
                    assertTrue(query.prompt.contains("wind km/h=8"))
                    assertTrue(query.prompt.contains("condition=Overcast"))
                    assertEquals(last + 1, finalRow.substringBefore(": ").substringAfterLast('-').toInt())
                    assertEquals(value, finalRow.substringAfter(": ").substringAfterLast(','))
                } else assertEquals("${last + 1}: 12,$value,8,10,Overcast,60,10000,1010", finalRow)
                assertEquals(last, query.starts.last())
            }
            val id = query.starts.first()
            if (query.final) "$id/2: $reason" else "$id/2"
        }
        assertEquals(batches.size, seen)
        assertTrue(result.text.endsWith(reason))
    }

    @Test fun onlyLongComparisonsPublishProgressAndCancellationStopsTheRound() = runTest {
        val p = planner(List(14) { row(it) }, PlanConstraints(2), "cycling")
        val reported = mutableListOf<PlanProgress>()
        val observer = PlanProgressObserver { reported += it }
        withContext(observer) {
            p.generate(p.batches(), true, { now }) { "0/2: $reason" }
            assertTrue(reported.isEmpty())
            p.generate(p.batches(true), true, { now }) {
                if (it.final) "0/2: $reason" else "${it.starts.first()}/2"
            }
        }
        assertEquals(listOf(PlanProgress(1, 2), PlanProgress(2, 2), PlanProgress(1, 1)), reported)
        var calls = 0
        assertFailsWith<kotlinx.coroutines.CancellationException> {
            withContext(PlanProgressObserver { if (it.group == 2) throw kotlinx.coroutines.CancellationException() }) {
                p.generate(p.batches(true), true, { now }) { calls++; "0/2" }
            }
        }
        assertEquals(1, calls)
    }

    private fun hiking(hours: Int) = planner(List(48) { i ->
        row(i, speed = i + 1.5, feels = i - 0.5).copy(
            temp = ForecastValue(i + 0.5, "°C"),
            precipProb = ForecastValue(30 + i, "%"),
            humidity = ForecastValue(90 - i, "%"),
            weatherCode = ForecastValue(if (i % 2 == 0) 61 else 3, "wmo code"),
            visibility = ForecastValue(12000 - i * 10, "m"),
            pressure = ForecastValue(1000.5 + i, "hPa")
        )
    }, PlanConstraints(hours), "hiking at 10:00")

    @Test fun compareTwoCompleteLongWindowsWithOneExplanationBeforeSplitting() = runTest {
        val p = hiking(5)
        val batches = p.batches()
        assertEquals(listOf(listOf(10, 34)), batches)
        var calls = 0
        val result = p.generate(batches, true, { now }) { query ->
            calls++
            assertTrue(query.final)
            assertEquals(1, query.maxChoices)
            assertEquals(112, query.outputTokens)
            assertTrue(query.prompt.contains("14: 14.5,13.5"))
            assertTrue(query.prompt.contains("38: 38.5,37.5"))
            "10/5: The lighter breeze makes the hike more comfortable."
        }
        assertEquals(1, calls)
        assertEquals(start.plusHours(10), result.firstStart)
        assertTrue(result.text.contains("15:00"))
        assertFailsWith<NoModelSuggestion> {
            p.generate(batches, true, { now }) {
                "10/5: The lighter breeze makes the hike more comfortable.\n34/5: The heat makes hydration important during the hike."
            }
        }
    }

    @Test fun impossibleComparisonIsDetectedBeforeLoadingTheEngine() {
        assertFailsWith<ForecastTooDetailed> { hiking(8).batches() }
    }

    @Test fun twoRecurringProfilesFitTogetherAndBothReachGemma() = runTest {
        val rows = List(48) { i -> row(i).copy(weatherCode = ForecastValue(if (i % 3 == 2) 3 else 77, "WMO")) }
        val p = planner(rows, text = "walking")
        assertEquals((0..47).toList(), p.batches().single())
        p.generate(p.batches(), true, { now }) { query ->
            assertEquals(3, query.maxChoices)
            assertEquals((0..47).toList(), query.labels.values.toList())
            assertTrue(query.labels.keys.all { Regex("[A-Za-z0-9_-]+").matches(it) })
            assertEquals(0, query.labels["P10_Snow_grains_12C_0000_id0"])
            assertEquals(2, query.labels["P10_Overcast_12C_0200_id2"])
            assertTrue(query.prompt.contains("Snow grains"))
            assertTrue(query.prompt.contains("Overcast"))
            "2/1: The gentle breeze makes walking comfortable."
        }
    }
}
