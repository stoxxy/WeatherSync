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

    @Test fun twoDayCalendarCannotOfferNextMondayForToday() = runTest {
        val forecast = Forecast(List(48) { row(it) }, 2, "Wrocław")
        val p = ForecastPlanner("Chcę dziś rysować kredą na chodniku.", forecast, start, PlanConstraints(1))
        val resolved = p.forRequest { q ->
            assertFalse(q.prompt.contains("2026-12-"))
            assertEquals("Monday_2026-12-14", q.decode("Monday"))
            assertEquals("Tuesday_2026-12-15", q.decode("Tomorrow"))
            assertEquals("OUTSIDE", q.decode("DayAfterTomorrow"))
            assertEquals("OUTSIDE", q.decode("Next_Monday"))
            assertEquals("OUTSIDE", q.decode("2026-12-21"))
            q.decode("Today")
        }
        assertEquals((0..23).toList(), resolved.batches().flatten())
        assertFailsWith<NoModelSuggestion> { p.forRequest { "Monday_2026-12-21" } }
    }

    @Test fun absentWeekdayIsOutsideAndMalformedAnswersNeverUnlockAllDates() = runTest {
        val p = ForecastPlanner("W środę", Forecast(List(48) { row(it) }, 2, "Test"), start, PlanConstraints())
        assertFailsWith<NoForecastWindow> {
            p.forRequest { q ->
                assertEquals("OUTSIDE", q.decode("Wednesday/unspecified"))
                assertEquals("OUTSIDE", q.decode("Yesterday/one_hour"))
                assertEquals("ANY", q.decode("None"))
                assertEquals("Monday_2026-12-14/unspecified", q.decode("Monday/unspecified"))
                q.decode("Wednesday/unspecified")
            }
        }
        for (invalid in listOf("", "None extra", "None/one_hour", "Unclear", "Yes_ANY", "Monday",
            "Monday_2026-12-21/one_hour", "2026-04-31/one_hour", "02-30/one_hour", "In_-1_days/one_hour")) {
            assertFailsWith<NoModelSuggestion> { p.forRequest { it.decode(invalid) } }
        }
    }

    @Test fun rollingTwoDayCalendarIncludesThePartialThirdDay() = runTest {
        val p = ForecastPlanner("Środa", Forecast(List(48) { row(it + 13) }, 2, "Test"),
            start.plusHours(12).plusMinutes(30), PlanConstraints())
        val resolved = p.forRequest { q ->
            assertEquals("Wednesday_2026-12-16/one_hour", q.decode("DayAfterTomorrow/one_hour"))
            assertEquals("OUTSIDE", q.decode("Thursday/one_hour"))
            q.decode("Wednesday/one_hour")
        }
        assertEquals((35..47).toList(), resolved.batches().flatten())
    }

    @Test fun cachedForecastDoesNotMoveTodayToTomorrowOrExtendCoverage() = runTest {
        val forecast = Forecast(List(48) { row(it) }, 2, "Test")
        val p = ForecastPlanner("Today", forecast, start.plusHours(23).plusMinutes(30), PlanConstraints())
        assertFailsWith<NoForecastWindow> {
            p.forRequest { q ->
                assertEquals("OUTSIDE", q.decode("Monday/unspecified"))
                assertEquals("Tuesday_2026-12-15/one_hour", q.decode("Tomorrow/one_hour"))
                q.decode("Today/unspecified")
            }
        }
        assertSame(p, p.forRequest { it.decode("None") })
    }

    @Test fun fixedProtocolDoesNotRevealTheForecastOrMoveRelativeDatesAcrossGaps() {
        val today = start.toLocalDate()
        val full = CalendarQuery(today, (0L..7L).mapTo(linkedSetOf(), today::plusDays), "x", false)
        val sparse = CalendarQuery(today, setOf(today.plusDays(2), today.plusWeeks(1)), "x", false)
        assertEquals(full.instructions, sparse.instructions)
        assertEquals(full.prompt, sparse.prompt)
        assertEquals(full.pattern, sparse.pattern)
        assertEquals("OUTSIDE", sparse.decode("Today"))
        assertEquals("OUTSIDE", sparse.decode("Monday"))
        assertEquals("OUTSIDE", sparse.decode("Tomorrow"))
        assertEquals("Monday_2026-12-21", sparse.decode("Next_Monday"))
        assertEquals("Wednesday_2026-12-16", sparse.decode("In_2_days"))
        assertEquals("OUTSIDE", full.decode("In_10_days"))
        assertEquals("", full.decode("Today/unspecified"))
    }

    @Test fun calendarDatesRespectLeapYearsAndNeverClampInvalidDays() {
        val leap = start.toLocalDate().withYear(2028).withMonth(2).withDayOfMonth(29)
        val q = CalendarQuery(leap.minusDays(1), setOf(leap.minusDays(1), leap), "x", false)
        assertEquals(leap, q.startDate(q.decode("02-29")))
        assertEquals(leap, q.startDate(q.decode("2028-02-29")))
        assertEquals("", q.decode("2027-02-29"))
        assertEquals("OUTSIDE", q.decode("2024-02-29"))
        val earlier = leap.minusYears(1)
        val ordinary = CalendarQuery(earlier, setOf(earlier), "x", false)
        assertEquals("OUTSIDE", ordinary.decode("02-29"))
    }

    @Test fun midnightWeekOmitsMissingAndUnusableDaysAndTheClosingMidnight() = runTest {
        val rows = (0..167).filterNot { it in 24..47 }.map {
            row(it, speed = if (it in 48..71) -1.0 else 8.0)
        }
        val p = ForecastPlanner("Sunday", Forecast(rows, 7, "Test"), start, PlanConstraints())
        p.forRequest { q ->
            for (day in listOf("Tomorrow", "DayAfterTomorrow", "Next_Monday")) {
                assertEquals("OUTSIDE", q.decode("$day/unspecified"))
            }
            for (day in listOf("Monday", "Thursday", "Friday", "Saturday", "Sunday")) {
                assertNotNull(q.startDate(q.decode("$day/unspecified")))
            }
            q.decode("Sunday/unspecified")
        }
    }

    @Test fun requestedDayOwnsAllStartsAcrossGroupsAndFinalComparison() = runTest {
        val today = start.plusHours(12).plusMinutes(23)
        val rows = List(168) { row(it + 13, speed = 5.0 + it / 10.0) }
        val p = ForecastPlanner("Going back home from the office this wednesday",
            Forecast(rows, 7, "Wrocław"), today, PlanConstraints())
        var calls = 0
        val resolved = p.forRequest { q ->
            calls++
            assertEquals("Monday_2026-12-14/unspecified", q.decode("Monday/unspecified"))
            assertEquals("Monday_2026-12-21/unspecified", q.decode("Next_Monday/unspecified"))
            assertTrue(q.prompt.contains("this wednesday"))
            assertFalse(q.prompt.contains("Wrocław"))
            assertTrue(Regex(q.pattern).matches("Wednesday/unspecified"))
            q.decode("Wednesday/unspecified")
        }
        val wednesday = resolved.batches(true)
        assertEquals(1, calls)
        assertEquals((35..58).toList(), wednesday.flatten())
        val result = resolved.generate(wednesday, true, { today }) { q ->
            assertTrue(q.starts.all { it in 35..58 })
            assertEquals(1, q.fixedDuration)
            assertFalse(q.classifyDuration)
            assertEquals(q.starts, q.labels.values.toList())
            for ((key, id) in q.labels) {
                val clock = start.plusHours(id + 13L).format(java.time.format.DateTimeFormatter.ofPattern("HHmm"))
                assertEquals(clock, key)
                assertTrue(q.prompt.contains("$clock=$id"))
            }
            if (!q.final) q.labels.keys.first() else "${q.starts.first()}/1: $reason"
        }
        assertEquals(start.plusDays(2), result.firstStart)
        assertFailsWith<NoModelSuggestion> {
            resolved.generate(wednesday, true, { today }) { q ->
                if (!q.final) q.labels.keys.first() else "138/1: $reason"
            }
        }
        assertEquals((155..167).toList(), p.forRequest { "Monday_2026-12-21/one_hour" }.batches().flatten())
        assertEquals((0..10).toList(), p.forRequest { "Monday_2026-12-14/unspecified" }.batches().flatten())
    }

    @Test fun blockedMissingOrInvalidCalendarDayNeverWidensTheSearch() = runTest {
        val rows = List(168) { i -> row(i + 13, speed = if (i in 35..58) 10.0 else 8.0) }
        fun weekly(limits: PlanConstraints) = ForecastPlanner("Wyjście w środę",
            Forecast(rows, 7, "Test"), start.plusHours(12), limits)
        for (limit in listOf(PlanConstraints(windBelowKmh = 10.0), PlanConstraints(startFrom = start.plusDays(3)))) {
            val p = weekly(limit)
            assertFailsWith<NoForecastWindow> {
                p.forRequest { q ->
                    assertTrue(Regex(q.pattern).matches("Wednesday/unspecified"))
                    q.decode("Wednesday/unspecified")
                }
            }
            assertEquals(p.batches(), p.forRequest { "ANY" }.batches())
        }
        val p = weekly(PlanConstraints())
        for (key in listOf("", "Sunday_2026-12-16", "Wednesday", "ANY extra")) {
            assertFailsWith<NoModelSuggestion> { p.forRequest { key } }
        }
        assertFailsWith<NoForecastWindow> { p.forRequest { "OUTSIDE" } }
        val short = planner(List(48) { row(it) })
        assertFailsWith<NoModelSuggestion> { short.forRequest { "Wednesday_2026-12-16/unspecified" } }
    }

    @Test fun dateRestrictsStartWithoutCuttingAnOvernightWindowOrBridgingGaps() = runTest {
        val onWednesday = "Wednesday_2026-12-16"
        val rows = List(96) { row(it) }
        val p = planner(rows, PlanConstraints(durationHours = 2))
        val bounded = p.forRequest { onWednesday }
        val days = bounded.batches()
        assertEquals((48..71).toList(), days.flatten())
        val result = bounded.generate(days, true, { now }) { q ->
            assertTrue(q.final)
            "71/2: $reason"
        }
        assertTrue(result.text.contains("2026-12-16 23:00 – 2026-12-17 01:00"))
        val gap = planner(rows.filterIndexed { i, _ -> i != 72 }, PlanConstraints(durationHours = 2))
        assertEquals((48..70).toList(), gap.forRequest { onWednesday }.batches().flatten())
    }

    @Test fun singleDaySkipsCalendarAndWeekAcrossYearBoundaryUsesLocalRequestDate() = runTest {
        val short = ForecastPlanner("Photos", Forecast(List(12) { row(it) }, 1, "Test"), now, PlanConstraints())
        assertSame(short, short.forRequest { error("Single day") })
        val newYearsEve = start.withDayOfMonth(31)
        val offset = java.time.temporal.ChronoUnit.HOURS.between(start, newYearsEve).toInt()
        val p = ForecastPlanner("tomorrow", Forecast(List(168) { row(offset + it) }, 7, "Test"),
            newYearsEve, PlanConstraints(1))
        val resolved = p.forRequest { q ->
            assertEquals("Friday_2027-01-01", q.decode("01-01"))
            assertEquals("OUTSIDE", q.decode("Next_Thursday"))
            assertNull(q.startDate("ANY"))
            q.decode("Tomorrow")
        }
        assertEquals((24..47).toList(), resolved.batches().flatten())
    }

    @Test fun datedDurationIsResolvedWithoutUsingForecastClockTimes() = runTest {
        val p = planner(List(96) { row(it) }, text = "This Wednesday for two hours")
        assertFailsWith<ConfirmPlanDuration> {
            p.forRequest { q ->
                q.decode("Wednesday/multiple_hours")
            }
        }
        assertFailsWith<NoModelSuggestion> { p.forRequest { "Wednesday_2026-12-16" } }
        val short = planner(List(12) { row(it) })
        assertFailsWith<NoForecastWindow> {
            short.forRequest { q ->
                q.decode("Wednesday/multiple_hours")
            }
        }
        val confirmed = planner(List(96) { row(it) }, PlanConstraints(2)).forRequest { q ->
            assertFalse(Regex(q.pattern).matches("Wednesday/one_hour"))
            q.decode("Wednesday")
        }
        assertEquals((48..71).toList(), confirmed.batches().flatten())
    }

    @Test fun datedEventKeysBindClockAndObservedRelationWithoutCrossingGaps() = runTest {
        val rows = List(48) { i -> row(i).copy(weatherCode = ForecastValue(if (i == 9) 45 else 3, "WMO")) }
        val s = planner(rows, PlanConstraints(durationHours = 1, startFrom = start.plusHours(8),
            finishBy = start.plusHours(11)), "Photos before fog on Monday")
            .forRequest { "Monday_2026-12-14" }
        val answer = s.generate(s.batches(), true, { now }) { q ->
            assertTrue(q.hasTimeline)
            assertEquals(8, q.labels["0800_before_Fog"])
            assertEquals(9, q.labels["0900_during_Fog"])
            assertEquals(10, q.labels["1000_after_Fog"])
            assertNull(q.labels["1000_before_Fog"])
            q.parse("""{"choices":[{"start":"0800_before_Fog","hours":1,"weather_benefit":"$reason"}]}""")
        }
        assertEquals(listOf(8), answer.selectedIds)
    }

    @Test fun onlyFeasiblePairReachesModelAtAll214Offsets() = runTest {
        var count = 0
        for (size in listOf(48, 168)) for (k in 0 until size - 1) {
            val rows = List(size) { i -> row(i, if (i in k..k + 1) 8.0 else 20.0) }
            val typed = planner(rows, PlanConstraints(2, 10.0))
            val all = planner(rows)
            // Free text does not authorize deleting inconvenient hours. Model quality
            // is measured independently. Here we only inspect its full candidate set.
            assertEquals((0 until size).toList(), all.batches().flatten())
            assertEquals((0 until size - 1).toList(), planner(rows, PlanConstraints(2)).batches().flatten())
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
            assertEquals(listOf(k), result.selectedIds)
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

    @Test fun strictThresholdsRejectExactEqualityAfterUnitConversion() {
        val metric = listOf(row(0, 3.3, "m/s"))
        assertFailsWith<NoForecastWindow> { planner(metric, PlanConstraints(1, 11.88)) }
        assertEquals(listOf(0), planner(metric, PlanConstraints(1, 11.881)).batches().single())
        val imperial = listOf(row(0, 5.0, "mi/h").copy(
            temp = ForecastValue(30.0, "°F"), apparentTemp = ForecastValue(26.6, "°F")))
        assertFailsWith<NoForecastWindow> { planner(imperial, PlanConstraints(1, 8.04672)) }
        assertFailsWith<NoForecastWindow> { planner(imperial, PlanConstraints(1, feelsAboveC = -3.0)) }
        assertEquals(listOf(0), planner(imperial, PlanConstraints(1, 8.04673, -3.01)).batches().single())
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

    @Test fun incompleteDurationAndNoSuggestionAreDifferentFailures() = runTest {
        val p = planner(List(3) { row(it) }, text = "Paseo en bicicleta durante 2 horas")
        assertFailsWith<ConfirmPlanDuration> { p.generate(p.batches(), true, { now }) { "2/2: $reason" } }
        assertFailsWith<NoModelSuggestion> {
            p.generate(p.batches(), true, { now }) { it.parse("""{"choices":[]}""") }
        }
    }

    @Test fun rejectsInventedPastIncompleteAndUnverifiedChoices() = runTest {
        val p = planner(List(3) { row(it) }, PlanConstraints(2, 10.0))
        for (raw in listOf("0/1: $reason", "2/2: $reason", "9/2: $reason", "0/2: Cold",
            "NONE", "0/2/before@2: A thunderstorm makes riding a poor choice.")) {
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
            if (query.final) "$id/2: $reason" else id.toString()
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
                if (it.final) "0/2: $reason" else it.starts.first().toString()
            }
        }
        assertEquals(listOf(PlanProgress(1, 2), PlanProgress(2, 2), PlanProgress(1, 1)), reported)
        var calls = 0
        assertFailsWith<kotlinx.coroutines.CancellationException> {
            withContext(PlanProgressObserver { if (it.group == 2) throw kotlinx.coroutines.CancellationException() }) {
                p.generate(p.batches(true), true, { now }) { calls++; "0" }
            }
        }
        assertEquals(1, calls)
    }

    private fun hiking(hours: Int) = planner(List(48) { i ->
        // The only two complete stretches below 60 km/h begin at 10 and 34.
        val speed = if (i % 24 in 10 until 10 + hours) i + 1.5 else 65.0
        row(i, speed = speed, feels = i - 0.5).copy(
            temp = ForecastValue(i + 0.5, "°C"),
            precipProb = ForecastValue(30 + i, "%"),
            humidity = ForecastValue(90 - i, "%"),
            weatherCode = ForecastValue(if (i % 2 == 0) 61 else 3, "wmo code"),
            visibility = ForecastValue(12000 - i * 10, "m"),
            pressure = ForecastValue(1000.5 + i, "hPa")
        )
    }, PlanConstraints(hours, 60.0), "hiking")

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
            assertEquals(1, query.maxChoices)
            assertEquals((0..47).toList(), query.labels.values.toList())
            assertTrue(query.labels.keys.all { Regex("[A-Za-z0-9_-]+").matches(it) })
            assertEquals(0, query.labels["Nighttime_10pct_Snow_grains_12C_0000_id0"])
            assertEquals(2, query.labels["Nighttime_10pct_Overcast_12C_0200_id2"])
            assertEquals(8, query.labels["Daytime_10pct_Overcast_12C_0800_id8"])
            assertEquals(19, query.labels["Daytime_10pct_Snow_grains_12C_1900_id19"])
            for ((key, id) in query.labels) {
                val prefix = key.substringBeforeLast('_').substringBeforeLast('_')
                assertTrue(query.prompt.contains("$prefix IDs "))
                assertEquals(id % 24 in 7..20, key.startsWith("Daytime_"))
            }
            assertTrue(query.prompt.contains("Snow grains"))
            assertTrue(query.prompt.contains("Overcast"))
            "2/1: The gentle breeze makes walking comfortable."
        }
    }

    @Test fun relativeProbabilitiesBelongToTheirOwnPeriodAndNeverExcludeAnExtreme() = runTest {
        val rows = List(48) { i ->
            val probability = when {
                i % 3 == 0 -> 55.0
                i % 24 in 7..20 -> 80.0
                else -> 5.0
            }
            row(i).copy(precipProb = ForecastValue(probability, "%"))
        }
        val p = planner(rows, PlanConstraints(1), "I need the highest chance of precipitation for photos.")
        p.generate(p.batches(), true, { now }) { q ->
            assertTrue(q.final)
            assertEquals(rows.indices.toList(), q.labels.values.toList())
            assertEquals(0, q.labels["Nighttime_highest_55pct_Overcast_12C_0000_id0"])
            assertEquals(9, q.labels["Daytime_lowest_55pct_Overcast_12C_0900_id9"])
            val key = "Daytime_highest_80pct_Overcast_12C_0800_id8"
            assertTrue(q.prompt.contains("Daytime_highest_80pct_Overcast_12C IDs"))
            q.parse("""{"choices":[{"start":"$key","hours":1,"weather_benefit":"This period offers the greatest chance of precipitation."}]}""")
        }.also { assertEquals(listOf(8), it.selectedIds) }
    }

    @Test fun aChangingForecastKeepsTheConditionAttachedToEachIntermediateId() = runTest {
        val forecast = List(25) { i -> row(i).copy(weatherCode = ForecastValue(if (i % 3 == 0) 45 else 3, "WMO")) }
        val p = planner(forecast, PlanConstraints(1), "Outdoor photos")
        val plan = p.generate(p.batches(forceSmallBatches = true), true, { now }) { q ->
            val start = q.starts.first()
            if (q.final) "$start/1: The conditions suit the planned activity."
            else {
                val key = q.labels.entries.first { it.value == start }.key
                assertTrue(key.startsWith("Fog") || q.starts.size == 1)
                assertTrue(Regex(q.pattern).matches(key))
                assertFalse(Regex(q.pattern).matches("Unobserved_id$start"))
                assertFalse(Regex(q.pattern).matches("INVALID"))
                key
            }
        }
        assertEquals(listOf(0), plan.selectedIds)
    }

    @Test fun requestsWithOppositeGoalsSeeTheSameChronologyAndLanguage() = runTest {
        val forecast = Forecast(List(8) { i ->
            row(i + 8).copy(weatherCode = ForecastValue(if (i in 4..5) 73 else 3, "WMO"))
        }, 1, "Wrocław, Poland")
        val prompts = listOf("Chcę fotografować padający śnieg.", "Chcę skończyć zdjęcia przed opadami śniegu.")
            .map { text ->
                val p = ForecastPlanner(text, forecast, now, PlanConstraints(1), "pl-PL")
                val requests = mutableListOf<PlanQuery>()
                p.generate(p.batches(), true, { now }) {
                    requests += it
                    "1/1: The light breeze helps steady the camera."
                }
                val q = requests.single()
                assertEquals((0..7).toList(), q.starts)
                assertEquals(0, q.labels["Overcast_during_0800"])
                assertEquals(4, q.labels["Moderate_snowfall_during_1200"])
                assertEquals(q.starts, q.labels.values.distinct())
                assertTrue(q.instructions.contains("Polish (polski)"))
                assertTrue(q.prompt.contains("08:00-12:00 Overcast, 12:00-14:00 Moderate snowfall, 14:00-16:00 Overcast"))
                assertTrue(q.prompt.endsWith(text))
                q.prompt.removeSuffix(text)
            }
        assertEquals(prompts.first(), prompts.last())
    }

    @Test fun timelineInAComparisonDoesNotFillAnUnseenGap() = runTest {
        val rows = List(6) { i -> row(i).copy(weatherCode = ForecastValue(if (i == 4) 73 else 3, "WMO")) }
        val p = planner(rows, PlanConstraints(1), "Photos outdoors")
        p.generate(listOf(listOf(0, 2, 4)), true, { now }) { q ->
            assertTrue(q.prompt.contains("00:00-01:00 Overcast, 02:00-03:00 Overcast, 04:00-05:00 Moderate snowfall"))
            assertFalse(q.prompt.contains("00:00-03:00"))
            "0/1: The light breeze helps steady the camera."
        }
    }

    @Test fun explanationMayReferToAConfirmedAdjacentEventButNotOneAcrossAGap() = runTest {
        val rows = List(8) { i -> row(i + 8).copy(weatherCode = ForecastValue(if (i in 4..5) 73 else 3, "WMO")) }
        val p = ForecastPlanner("Zdjęcia przed śniegiem", Forecast(rows, 1, "Wrocław, Poland"),
            now, PlanConstraints(1), "pl")
        val why = "Wybór tego czasu pozwala na wykonanie zdjęć przed rozpoczęciem opadów śniegu"
        suspend fun choose(clock: String, relation: String, reason: String = why,
                           ids: List<Int> = rows.indices.toList()) =
            p.generate(listOf(ids), true, { now }) { q ->
                assertTrue(q.hasTimeline)
                q.parse("""{"choices":[{"start":"Moderate_snowfall_${relation}_${clock.replace(":", "")}","hours":1,"weather_benefit":"$reason"}]}""")
            }
        val suggested = choose("11:00", "before")
        assertEquals(listOf(3), suggested.selectedIds)
        assertTrue(suggested.text.endsWith("$why."))
        assertFailsWith<NoModelSuggestion> { choose("11:00", "during") }
        assertFailsWith<NoModelSuggestion> { choose("11:00", "none") }
        assertFailsWith<NoModelSuggestion> { choose("12:00", "before") }
        assertFailsWith<NoModelSuggestion> { choose("14:00", "before") }
        assertFailsWith<NoModelSuggestion> { choose("14:00", "before", ids = listOf(0, 2, 4, 6)) }
        assertFailsWith<NoModelSuggestion> { choose("11:00", "before", ids = listOf(1, 3, 5, 7)) }
        assertEquals(listOf(1), choose("09:00", "before").selectedIds)
        assertEquals(listOf(7), choose("15:00", "after", "Zdjęcia po zakończeniu opadów śniegu.").selectedIds)
        assertFailsWith<NoModelSuggestion> { choose("11:00", "before", "It will snow in 1 hour") }
    }

    @Test fun deadlineKeepsTheWeatherChangeVisibleWithoutAllowingTheEventAsAStart() = runTest {
        val rows = List(7) { i -> row(i + 8).copy(weatherCode = ForecastValue(if (i >= 4) 73 else 3, "WMO")) }
        val p = planner(rows, PlanConstraints(1, finishBy = start.plusHours(12)), "Finish photos before snowfall")
        val plan = p.generate(p.batches(), true, { now }) { q ->
            assertEquals(listOf(0, 1, 2, 3), q.starts)
            assertFalse(4 in q.labels.values)
            assertTrue(q.prompt.contains("12:00-13:00 Moderate snowfall"))
            assertTrue(q.prompt.contains("MON"))
            q.parse("""{"choices":[{"start":"Moderate_snowfall_before_1000","hours":1,"weather_benefit":"This leaves time before the snowfall."}]}""")
        }
        assertEquals(listOf(2), plan.selectedIds)
    }

    @Test fun eventAfterMissingHourCannotSupportClaimAboutOnset() = runTest {
        val rows = listOf(row(8), row(10).copy(weatherCode = ForecastValue(73, "WMO")))
        val p = planner(rows, PlanConstraints(1), "Finish photos before snowfall")
        assertFailsWith<NoModelSuggestion> {
            p.generate(p.batches(), true, { now }) { q ->
                q.parse("""{"choices":[{"start":"Moderate_snowfall_before_0800","hours":1,"weather_benefit":"Finish safely before the forecast snowfall."}]}""")
            }
        }
    }

    @Test fun afterRequiresAnObservedChangeAtTheStartOfTheChosenHour() = runTest {
        val rows = List(4) { i -> row(i).copy(weatherCode = ForecastValue(if (i == 1) 45 else 3, "WMO")) }
        val p = planner(rows, PlanConstraints(1), "Take pictures after fog has lifted")
        val answer = p.generate(p.batches(), true, { now }) { q ->
            q.parse("""{"choices":[{"start":"Fog_after_0200","hours":1,"weather_benefit":"The fog has cleared for photography"}]}""")
        }
        assertEquals(listOf(2), answer.selectedIds)
    }

    @Test fun equalClockTimesOnDifferentDaysNeverShareALabel() = runTest {
        val rows = List(25) { i -> row(i).copy(weatherCode = ForecastValue(if (i == 12) 73 else 3, "WMO")) }
        val p = planner(rows, PlanConstraints(1), "Photos outdoors")
        p.generate(p.batches(), true, { now }) { q ->
            assertFalse(q.prompt.contains("Timeline:"))
            assertEquals((0..24).toList(), q.labels.values.toList())
            "0/1: The light breeze helps steady the camera."
        }
    }

    @Test fun freeTextNeverPrunesStartsByLanguageOrTimeWords() = runTest {
        val hours = List(48) { row(it) }
        val requests = listOf("A 2-hour walk tomorrow morning", "Spacer jutro rano przez 2 godziny",
            "Прогулка завтра утром 2 часа", "Paseo mañana por la mañana durante 2 horas",
            "Photograph the night sky before morning", "Find a time outside the morning rush")
        for (text in requests) {
            val p = planner(hours, text = text)
            assertEquals((0..47).toList(), p.batches().flatten())
            var calls = 0
            p.generate(p.batches(), true, { now }) {
                calls++
                assertTrue(it.prompt.contains(text))
                assertNull(it.fixedDuration)
                "30/2: The gentle breeze makes walking pleasant."
            }
            assertEquals(1, calls)
        }
    }

    @Test fun checkActualEndAndEveryFeelsLikeValueAcrossMidnight() = runTest {
        val rows = List(48) { i -> row(i, feels = if (i in 23..24) 6.0 else 5.0) }
        val limits = PlanConstraints(2, 10.0, 5.0, start.plusHours(22).plusMinutes(30), start.plusHours(25))
        val eligible = planner(rows, limits)
        assertEquals(listOf(23), eligible.batches().single())
        assertFailsWith<NoForecastWindow> {
            planner(rows, limits.copy(finishBy = start.plusHours(25).minusMinutes(1)))
        }
        assertFailsWith<NoForecastWindow> {
            planner(rows, limits.copy(startFrom = start.plusHours(23).plusMinutes(1), finishBy = null))
        }
        val fahrenheit = rows.map {
            it.copy(temp = ForecastValue(53.6, "°F"),
                apparentTemp = ForecastValue(if (it.apparentTemp.value == 6.0) 42.8 else 41.0, "°F"))
        }
        assertEquals(listOf(23), planner(fahrenheit, limits.copy(startFrom = null, finishBy = null)).batches().single())
        assertFailsWith<NoForecastWindow> { planner(fahrenheit, limits.copy(feelsAboveC = 6.0)) }
        val inferred = planner(rows, PlanConstraints(finishBy = start.plusHours(25)), "Una excursión")
        assertFailsWith<ConfirmPlanDuration> {
            inferred.generate(inferred.batches(), true, { now }) { "24/2: $reason" }
        }
    }

    @Test fun onlyFinalComparisonCanRequestConfirmationOfALongerDuration() = runTest {
        val p = planner(List(26) { row(it) }, text = "Paseo durante 2 horas")
        val batches = p.batches(true)
        var calls = 0
        assertFailsWith<ConfirmPlanDuration> {
            p.generate(batches, true, { now }) { q ->
                calls++
                if (q.final) {
                    q.parse("""{"requested_duration":"multiple_hours","choices":[]}""")
                } else q.starts.first().toString()
            }
        }
        assertEquals(batches.size + 1, calls)
    }

    @Test fun groupedRequestCannotCopyAnIdIntoTheDurationField() = runTest {
        val p = planner(List(24) { row(it) }, text = "Taking a walk")
        val result = p.generate(p.batches(true), true, { now }) { q ->
            if (!q.final) {
                if (19 in q.starts) "19" else "0"
            } else {
                assertTrue(q.schema().contains("requested_duration"))
                assertFalse(q.schema().contains("\"hours\""))
                val key = q.labels.entries.first { it.value == 19 }.key
                fun raw(duration: String) =
                    """{$duration,"choices":[{"start":"$key","weather_benefit":"$reason"}]}"""
                assertEquals("", q.parse(raw("\"hours\":19")))
                assertEquals("", q.parse(raw("\"requested_duration\":19")))
                assertEquals("19/1: $reason", q.parse(raw("\"requested_duration\":\"one_hour\"")))
                q.parse(raw("\"requested_duration\":\"unspecified\""))
            }
        }
        assertEquals(listOf(19), result.selectedIds)
        assertFalse(result.text.contains(" – "))
    }

    @Test fun oneGroupCannotVetoAnInformalRequestOrNameAnotherGroupsStart() = runTest {
        val input = "Talking a walk with my gf"
        val p = planner(List(36) { row(it) }, text = input)
        val batches = p.batches(forceSmallBatches = true)
        assertEquals(3, batches.size)
        for (missed in batches.indices) for (badKey in listOf("INVALID", "NONE", "", "200", "10/17")) {
            val expected = batches.filterIndexed { i, _ -> i != missed }.map { it.first() }
            var group = 0
            val result = p.generate(batches, true, { now }) { q ->
                assertTrue(q.prompt.contains(input))
                if (!q.final) {
                    assertFalse(q.instructions.contains("INVALID"))
                    val grammar = Regex(q.pattern)
                    assertFalse(grammar.matches(badKey))
                    assertTrue(q.labels.keys.all { grammar.matches(it) })
                    if (group++ == missed) badKey else q.starts.first().toString()
                } else {
                    assertEquals(expected, q.starts)
                    "${expected.last()}/1: The light wind makes a stroll comfortable."
                }
            }
            assertEquals(3, group)
            assertEquals(listOf(expected.last()), result.selectedIds)
        }
    }

    @Test fun exhaustedGroupsOrFinalAbstentionNeverCreateAFallback() = runTest {
        val p = planner(List(24) { row(it) }, text = "A quick walk")
        val batches = p.batches(true)
        assertFailsWith<NoModelSuggestion> {
            p.generate(batches, true, { now }) { q ->
                assertFalse(q.final)
                if (q.starts.first() == 0) "12" else "0" // Both IDs exist, each in the wrong group.
            }
        }
        assertFailsWith<NoModelSuggestion> {
            p.generate(batches, true, { now }) { q ->
                if (q.final) q.parse("""{"requested_duration":"unspecified","choices":[]}""") else q.starts.first().toString()
            }
        }
    }

    @Test fun timeFieldsAndThresholdsCanBeParsedAndClearedIndependently() {
        val form = com.weathersync.features.activityPlanning.presentation.PlanConstraintInput(
            "2", "10,1", "−3,5", "2026-12-14T23:00", "2026-12-15T01:00")
        assertEquals(PlanConstraints(2, 10.1, -3.5, start.plusHours(23), start.plusHours(25)), form.parse(2))
        assertNull(form.copy(until = "2026-12-15T00:59").parse(2))
        assertNull(form.copy(from = "tomorrow").parse(2))
        for (bad in listOf("NaN", "1.2.3", "Infinity", "-", "e2")) {
            assertNull(form.copy(feelsAbove = bad).parse(2))
        }
        assertEquals(PlanConstraints(2, 10.1), form.copy(from = null, until = null, feelsAbove = "").parse(2))
    }

    @Test fun inconsistentUnitsOrMalformedWeatherCannotCreateAWindow() {
        val sample = row(0)
        for (bad in listOf(sample.copy(weatherCode = ForecastValue(3.9, "wmo code")),
            sample.copy(startSkyCode = 98), sample.copy(humidity = ForecastValue(20.0, "mm")),
            sample.copy(pressure = ForecastValue(1010.0, "Pa")))) {
            assertFailsWith<NoForecastWindow> { planner(listOf(bad)) }
        }
    }
}
