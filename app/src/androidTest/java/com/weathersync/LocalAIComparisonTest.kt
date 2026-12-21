package com.weathersync

import android.app.Instrumentation
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.features.activityPlanning.data.ForecastValue
import com.weathersync.features.activityPlanning.data.SingleForecast
import com.weathersync.features.activityPlanning.data.toForecast
import com.weathersync.features.activityPlanning.domain.PlanConstraints
import com.weathersync.features.activityPlanning.local.LocalPlannerStore
import com.weathersync.utils.ai.CalendarQuery
import com.weathersync.utils.ai.ConfirmPlanDuration
import com.weathersync.utils.ai.LocalWeatherAI
import com.weathersync.utils.ai.isCompletePlannerExplanation
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicLong

@RunWith(AndroidJUnit4::class)
class LocalAIComparisonTest {
    private fun planReasons(message: String): List<String> =
        Json.parseToJsonElement(message.substringAfter("JSON:\n")).jsonObject.getValue("choices").jsonArray
            .map {
                val reason = it.jsonObject.getValue("weather_benefit").jsonPrimitive.content.trim()
                // The display parser can append only final punctuation to a closed JSON string.
                if (reason.lastOrNull()?.isLetter() == true) "$reason." else reason
            }

    @Test fun replayWalkingExplanationsOnCpu() {
        assumeTrue("Device replay is opt-in", InstrumentationRegistry.getArguments().getString("walkingReplay") == "true")
        walk("walking", daytime = true)
    }

    @Test fun replayNightWalkOnCpu() {
        assumeTrue("Device replay is opt-in", InstrumentationRegistry.getArguments().getString("nightWalkReplay") == "true")
        walk("walking at night", daytime = false)
    }

    @Test fun replaySnowGrainsOnCpu() {
        assumeTrue("Device replay is opt-in", InstrumentationRegistry.getArguments().getString("grainsReplay") == "true")
        walk("I want to photograph falling snow grains in the daytime.", daytime = true, snow = true)
    }

    private fun walk(request: String, daytime: Boolean, snow: Boolean = false) {
        val now = LocalDateTime.of(2026, 12, 11, 14, 0)
        val rows = (1..48).map { offset ->
            SingleForecast(
                time = ForecastValue(now.plusHours(offset.toLong()).toString(), "iso8601"),
                temp = ForecastValue(if (offset % 3 == 0) 3.0 else 1.0, "°C"),
                apparentTemp = ForecastValue(0.0, "°C"),
                humidity = ForecastValue(75.0, "%"),
                windSpeed = ForecastValue(9.4, "km/h"),
                precipProb = ForecastValue(if (offset % 3 == 0) 25.0 else 43.0, "%"),
                weatherCode = ForecastValue(if (offset % 3 == 0) 3 else 77, "wmo code"),
                visibility = ForecastValue(10_000.0, "m"),
                pressure = ForecastValue(1010.0, "hPa")
            )
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ai = LocalWeatherAI(LocalPlannerStore(context), { now })
        fun report(message: String) {
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\n$message\n")
            })
        }
        val generated = mutableSetOf<String>()
        val dates = mutableListOf<String>()
        var calls = 0
        val started = SystemClock.elapsedRealtime()
        val answer = runBlocking {
            ai.plan(request, Forecast(rows, 2, "Wrocław, Poland"), true) { message ->
                if (message.startsWith("Planner starts=")) calls++
                if (message.startsWith("Planner calendar:")) dates += message.substringAfter(": ")
                report(message)
                if (message.startsWith("Planner raw JSON:")) generated += planReasons(message)
            }
        }.text
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
            putString(Instrumentation.REPORT_KEY_STREAMRESULT,
                "\nRequest=$request elapsedMs=${SystemClock.elapsedRealtime() - started}\n$answer\n")
        })
        assertEquals("Do not invent a date", listOf("ANY"), dates)
        assertEquals("The two recurring weather profiles should fit in one weather comparison", 1, calls)
        // The prompt changes. The weather, possible starts, and decoding settings stay identical.
        val allowed = rows.filter { row ->
            (LocalDateTime.parse(row.time.value.toString()).hour in 7..20) == daytime &&
                row.temp.value == (if (snow) 1.0 else 3.0) && row.precipProb.value == (if (snow) 43.0 else 25.0)
        }.map { row ->
            "${LocalDateTime.parse(row.time.value.toString()).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))}" +
                " · ${row.temp.value} ${row.temp.unit} · ${row.windSpeed.value} ${row.windSpeed.unit} · ${row.precipProb.value}${row.precipProb.unit}"
        }.toSet()
        val selected = answer.trim().split("\n\n")
        assertTrue("Expected 1–3 time windows", selected.size in 1..3)
        val headers = selected.map { it.substringBefore('\n') }
        assertEquals(headers.size, headers.distinct().size)
        val reasons = selected.map { it.substringAfter('\n', "").trim() }
        assertEquals(reasons.size, reasons.distinct().size)
        assertTrue("Every explanation must be written by the model", generated.containsAll(reasons))
        for (item in selected) {
            assertTrue("Expected snow grains=$snow, daytime=$daytime for $request", item.substringBefore('\n') in allowed)
            assertTrue("Expected a complete explanation", isCompletePlannerExplanation(item.substringAfter('\n', ""), request))
        }
    }

    /** A single-batch replay cannot exercise the native numeric selector. */
    @Test fun replaySplitForecastOnCpu() {
        assumeTrue("Requires an imported model", InstrumentationRegistry.getArguments().getString("splitReplay") == "true")
        val now = LocalDateTime.of(2026, 12, 14, 6, 30)
        val start = now.plusMinutes(30)
        val rows = List(14) { i ->
            SingleForecast(
                ForecastValue(start.plusHours(i.toLong()).toString(), "iso8601"),
                ForecastValue(18.0, "°C"), ForecastValue(65.0, "%"), ForecastValue(17.0, "°C"),
                ForecastValue(8.0, "km/h"), ForecastValue(5.0, "%"), ForecastValue(1, "WMO"),
                ForecastValue(10000.0, "m"), ForecastValue(1010.0, "hPa")
            )
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ai = LocalWeatherAI(LocalPlannerStore(instrumentation.targetContext), { now }, multipass = true)
        val replies = mutableListOf<String>()
        val plan = runBlocking {
            ai.plan("Cycling for two hours", Forecast(rows, 2, "Wrocław, Poland"), true, PlanConstraints(2, 10.0)) {
                replies += it
                instrumentation.sendStatus(2, Bundle().apply {
                    putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\n$it\n")
                })
            }
        }
        val stages = replies.filter { it.startsWith("Planner starts=") }.map { it.substringBefore(" reply:") }
        assertEquals(listOf(
            "Planner starts=12 final=false",
            "Planner starts=1 final=false",
            "Planner starts=2 final=true"
        ), stages)
        assertTrue(plan.firstStart in start..start.plusHours(12))
        val reasons = planReasons(replies.single { it.startsWith("Planner raw JSON:") })
        for (window in plan.text.split("\n\n")) {
            assertTrue(window.substringAfter('\n') in reasons)
            assertTrue(window.substringBefore('\n').endsWith(" · 18.0 °C · 8.0 km/h · 5.0%"))
        }
    }

    private enum class Profile(val temp: Double, val wind: Double, val chance: Double, val code: Int, val humidity: Double) {
        RAIN(12.0, 17.0, 95.0, 63, 92.0),
        CLOUDS(14.0, 12.0, 35.0, 3, 80.0),
        CLEAR(17.0, 8.0, 5.0, 0, 64.0)
    }

    private fun fixture(start: LocalDateTime, profiles: List<Profile>): Forecast {
        val rows = profiles.mapIndexed { i, p ->
            SingleForecast(
                ForecastValue(start.plusHours(i.toLong()).toString(), "iso8601"),
                ForecastValue(p.temp, "°C"), ForecastValue(p.humidity, "%"),
                ForecastValue(p.temp - 1.0, "°C"), ForecastValue(p.wind, "km/h"),
                ForecastValue(p.chance, "%"), ForecastValue(p.code, "WMO"),
                ForecastValue(10_000.0, "m"), ForecastValue(1012.0, "hPa")
            )
        }
        return Forecast(rows, (rows.size + 23) / 24, "Poznań, Poland")
    }

    /** Expected indices stay entirely in test code. The planner receives the full forecast. */
    private fun replayGoals(
        start: LocalDateTime, forecast: Forecast, goals: Map<String, IntRange>,
        constraints: PlanConstraints = PlanConstraints(durationHours = 1),
        expectGroups: Boolean = false,
        now: LocalDateTime = start.minusMinutes(30),
        expectCalendar: Boolean = false
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ai = LocalWeatherAI(LocalPlannerStore(instrumentation.targetContext), { now })
        fun report(message: String) {
            instrumentation.sendStatus(2, Bundle().apply {
                putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\n$message\n")
            })
        }
        val failures = mutableListOf<String>()
        for ((request, expected) in goals) {
            val replies = mutableListOf<String>()
            report("Start=$start hours=${forecast.forecast.size} request=$request expectedIds=$expected")
            val started = SystemClock.elapsedRealtime()
            try {
                val answer = runBlocking {
                    ai.plan(request, forecast, true, constraints) {
                        replies += it
                        report(it)
                    }
                }
                if (expectGroups) {
                    check(replies.single { it.startsWith("Planner calendar:") } == "Planner calendar: ANY")
                    val picks = replies.filter { it.startsWith("Planner group selection:") }
                    check(picks.size > 1 && picks.none { it.substringAfter(": ").trim() in setOf("", "NONE", "INVALID") })
                    check(replies.count { it.startsWith("Planner raw JSON:") } == 1)
                }
                if (expectCalendar) {
                    val calendar = replies.single { it.startsWith("Planner calendar:") }
                    val groups = replies.filter { it.startsWith("Planner group selection:") }
                    check(groups.size in 1..4) { "Expected groups for one day, got ${groups.size}" }
                    check(replies.indexOf(calendar) < replies.indexOf(groups.first())) { "Calendar must precede ranking" }
                }
                val ids = answer.selectedIds
                report("Selected source IDs=$ids\n${answer.text}")
                check(ids.isNotEmpty() && ids.all { it in expected }) { "Expected only IDs in $expected, got $ids" }
                check(answer.firstStart == start.plusHours(ids.min().toLong())) { "Displayed start disagrees with source" }
                val reasons = planReasons(replies.single { it.startsWith("Planner raw JSON:") })
                val cards = answer.text.split("\n\n")
                check(cards.size == ids.size)
                cards.zip(ids).forEach { (card, id) ->
                    val row = forecast.forecast[id]
                    val time = row.time.value.toString().replace('T', ' ')
                    check(card.startsWith(time)) { "Displayed date or time disagrees with source" }
                    val reason = card.substringAfter('\n', "")
                    check(reason in reasons && isCompletePlannerExplanation(reason, request)) { "Untraceable explanation" }
                    val facts = "${row.temp.value} °C · ${row.windSpeed.value} km/h · ${row.precipProb.value}%"
                    check(card.substringBefore('\n').endsWith(facts)) { "Displayed weather disagrees with source" }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // Preserve both sides of the comparison even if the first request failed.
                failures.add("$request -> $e")
            } finally {
                report("Request elapsedMs=${SystemClock.elapsedRealtime() - started}")
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun replayOppositeGoalsOnCpu() {
        assumeTrue("Requires an imported model", InstrumentationRegistry.getArguments().getString("intentReplay") == "true")
        val start = LocalDateTime.of(2027, 5, 6, 8, 0)
        val forecast = fixture(start, List(9) { i ->
            when (i) {
                in 0..2 -> Profile.RAIN
                in 3..5 -> Profile.CLOUDS
                else -> Profile.CLEAR
            }
        })
        replayGoals(start, forecast, linkedMapOf(
            "I want to film a city square while it is raining." to 0..2,
            "I want to film a city square under a completely clear sky." to 6..8
        ))
    }

    /** A compressible week tests horizon coverage, not worst-case memory or latency. */
    @Test fun replayWeekOnCpu() {
        assumeTrue("Requires an imported model", InstrumentationRegistry.getArguments().getString("weekReplay") == "true")
        val start = LocalDateTime.of(2027, 5, 10, 0, 0)
        val forecast = fixture(start, List(168) { i ->
            when {
                i in 156..159 -> Profile.CLEAR
                i % 24 in 5..10 -> Profile.RAIN
                else -> Profile.CLOUDS
            }
        })
        replayGoals(start, forecast, mapOf("I need a cloudless sky for landscape photography." to 156..159))
    }

    /** The same 168 hours include a clear Sunday. Only the requested weekday changes. */
    @Test fun replayCalendarOnCpu() {
        assumeTrue("Requires an imported model", InstrumentationRegistry.getArguments().getString("calendarReplay") == "true")
        val now = LocalDateTime.of(2026, 12, 14, 12, 23)
        val start = now.withMinute(0).plusHours(1)
        val week = changingForecast(start, hours = 168)
        val clear = fixture(start, listOf(Profile.CLEAR)).forecast.single()
        val forecast = week.copy(forecast = week.forecast.mapIndexed { i, row ->
            if (start.plusHours(i.toLong()).dayOfWeek == DayOfWeek.SUNDAY) {
                clear.copy(time = row.time, pressure = row.pressure)
            } else row
        })
        fun idsOn(date: LocalDate): IntRange {
            val first = ChronoUnit.HOURS.between(start, date.atStartOfDay()).toInt()
            return first until first + 24
        }
        replayGoals(start, forecast, linkedMapOf(
            "Going back home from the office this wednesday" to idsOn(LocalDate.of(2026, 12, 16)),
            "Going back home from the office this friday" to idsOn(LocalDate.of(2026, 12, 18))
        ), constraints = PlanConstraints(), now = now, expectCalendar = true)
    }

    /** Isolate day interpretation from ranking. Keep all outcomes, including failures. */
    @OptIn(com.google.ai.edge.litertlm.ExperimentalApi::class)
    @Test fun replayDayInterpretationOnCpu() {
        assumeTrue("Requires an imported model", InstrumentationRegistry.getArguments().getString("dayReplay") == "true")
        val today = LocalDate.of(2026, 12, 14)
        val cases = linkedMapOf(
            "Taking a walk with my dog" to "ANY",
            "Going back home from the office tomorrow" to "Tuesday_2026-12-15/unspecified",
            "Wracam z biura do domu w tę środę" to "Wednesday_2026-12-16/unspecified",
            "В эту среду поеду домой из офиса" to "Wednesday_2026-12-16/unspecified",
            "I want to take a walk for two hours this Wednesday" to "Wednesday_2026-12-16/multiple_hours"
        )
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val store = LocalPlannerStore(instrumentation.targetContext)
        val ai = LocalWeatherAI(store)
        val errors = mutableListOf<String>()
        runBlocking {
            store.withTextEngine { engine ->
                suspend fun checkDay(dates: Set<LocalDate>, request: String, expected: String, inferDuration: Boolean) {
                    val q = CalendarQuery(today, dates, request, inferDuration)
                    val started = SystemClock.elapsedRealtime()
                    val actual = with(ai) { engine.readCalendar(q) }
                    val ms = SystemClock.elapsedRealtime() - started
                    val line = "Day request=$request expected=$expected actual=$actual elapsedMs=$ms"
                    instrumentation.sendStatus(2, Bundle().apply {
                        putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\n$line\n")
                    })
                    if (actual != expected) errors += line
                }
                val rollingWeek = (0L..7L).mapTo(linkedSetOf(), today::plusDays)
                for ((request, expected) in cases) {
                    checkDay(rollingWeek, request, expected, inferDuration = true)
                }
                // Reproduce the calendar input of C05 (one hour set in the form).
                val twoDays = setOf(today, today.plusDays(1))
                checkDay(twoDays, "Chcę dziś rysować kredą na chodniku.", "Monday_2026-12-14", inferDuration = false)
                checkDay(twoDays, "Chcę w środę rysować kredą na chodniku.", "OUTSIDE", inferDuration = false)
            }
        }
        assertTrue(errors.joinToString("\n"), errors.isEmpty())
    }

    /** Vary all weather fields so the model has to rank across groups of different hours. */
    @Test fun replayChangingForecastOnCpu() {
        assumeTrue("Requires an imported model", InstrumentationRegistry.getArguments().getString("changingReplay") == "true")
        val start = LocalDateTime.of(2027, 5, 10, 0, 0)
        replayGoals(start, changingForecast(start), mapOf("I want to take photos while it is foggy." to 30..32))
    }

    /** Exercise the default form path with a typo and an abbreviation, not a one-batch forecast. */
    @Test fun replayInformalActivityOnCpu() {
        assumeTrue("Requires an imported model", InstrumentationRegistry.getArguments().getString("informalReplay") == "true")
        val start = LocalDateTime.of(2027, 5, 10, 12, 0)
        val forecast = changingForecast(start)
        replayGoals(start, forecast, mapOf("Talking a walk with my gf" to forecast.forecast.indices),
            constraints = PlanConstraints(), expectGroups = true)
    }

    @Test fun replayLongerActivityOnCpu() {
        assumeTrue("Requires an imported model", InstrumentationRegistry.getArguments().getString("longerReplay") == "true")
        val start = LocalDateTime.of(2027, 5, 10, 12, 0)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ai = LocalWeatherAI(LocalPlannerStore(instrumentation.targetContext), { start.minusMinutes(30) })
        val replies = mutableListOf<String>()
        val confirmed = try {
            runBlocking {
                ai.plan("I want to take a walk for two hours.", changingForecast(start), true) { message ->
                    replies += message
                    instrumentation.sendStatus(2, Bundle().apply {
                        putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\n$message\n")
                    })
                }
            }
            false
        } catch (_: ConfirmPlanDuration) { true }
        assertTrue("Do not shorten a multi-hour activity", confirmed)
        assertTrue(replies.count { it.startsWith("Planner group selection:") } > 1)
        assertTrue(replies.single { it.startsWith("Planner raw JSON:") }.contains("multiple_hours"))
    }

    private fun changingForecast(start: LocalDateTime, hours: Int = 48): Forecast {
        val base = fixture(start, List(hours) { Profile.CLOUDS })
        return base.copy(forecast = base.forecast.mapIndexed { i, row ->
            val hour = start.plusHours(i.toLong()).hour
            val fog = i >= 24 && hour in 6..8
            val temp = (170 - 7 * kotlin.math.abs(hour - 15) + i / 24) / 10.0
            row.copy(
                temp = ForecastValue(temp, "°C"),
                apparentTemp = ForecastValue(kotlin.math.round((temp - 1.0) * 10) / 10.0, "°C"),
                windSpeed = ForecastValue(if (fog) 3.0 else (85 + i % 23) / 10.0, "km/h"),
                precipProb = ForecastValue(10.0 + i % 15, "%"),
                weatherCode = ForecastValue(if (fog) 45 else 3, "WMO"),
                visibility = ForecastValue(if (fog) 250.0 else 10000.0 + i * 10, "m"),
                humidity = ForecastValue(if (fog) 99.0 else 80.0 - i % 13, "%"),
                pressure = ForecastValue((10160 - i) / 10.0, "hPa")
            )
        })
    }

    @Test fun replaySavedForecast() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Device benchmark is opt-in", args.getString("weatherBenchmark") == "true")
        val repeats = (args.getString("repeats") ?: "1").toInt()
        require(repeats in 1..50)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val report = File(context.noBackupFilesDir, "local-ai-comparison.csv")
        runBlocking {
            val store = LocalPlannerStore(context)
            val snapshot = requireNotNull(store.readForecast()) { "First refresh a forecast online" }
            val model = File(context.noBackupFilesDir, "planner.litertlm")
            require(model.isFile) { "Import the model on the activity planning screen first" }
            val digest = MessageDigest.getInstance("SHA-256")
            model.inputStream().buffered().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            val modelId = digest.digest().joinToString("") { "%02x".format(it) }
            val forecast = snapshot.data.copy(locality = snapshot.locality).toForecast(snapshot.days)
            val now = LocalDateTime.ofInstant(snapshot.fetchedAt, ZoneId.of(snapshot.zone))
            if (!report.exists()) report.writeText("model_sha256,forecast_fetched_at,horizon,trial,scenario,elapsed_ms,sampled_peak_pss_kib,items,status\n")

            suspend fun record(trial: Int, scenario: String, run: suspend () -> Int) = coroutineScope {
                val peak = AtomicLong(Debug.getPss())
                val sampler = launch(Dispatchers.IO) {
                    while (isActive) {
                        val sample = Debug.getPss()
                        peak.updateAndGet { maxOf(it, sample) }
                        delay(200)
                    }
                }
                val start = SystemClock.elapsedRealtime()
                var status = "ok"
                var items = 0
                try {
                    items = run()
                } catch (e: Exception) {
                    status = e.javaClass.simpleName
                    if (e is CancellationException) throw e
                } finally {
                    val elapsed = SystemClock.elapsedRealtime() - start
                    sampler.cancelAndJoin()
                    report.appendText("$modelId,${snapshot.fetchedAt},${snapshot.days},$trial,$scenario,$elapsed,${peak.get()},$items,$status\n")
                }
                status == "ok"
            }

            var success = true
            for (trial in 1..repeats) {
                for (multipass in if (trial % 2 == 1) listOf(false, true) else listOf(true, false)) {
                    val ai = LocalWeatherAI(store, { now }, multipass)
                    val plannerOK = record(trial, if (multipass) "batches12" else "adaptive") {
                        val answer = ai.plan("walking", forecast, true).text
                        require(answer.isNotBlank())
                        Regex("""(?m)^\d{4}-\d{2}-\d{2} """).findAll(answer).count()
                    }
                    success = success && plannerOK
                }
            }
            assertTrue("Inspect local-ai-comparison.csv for failures", success)
        }
    }
}
