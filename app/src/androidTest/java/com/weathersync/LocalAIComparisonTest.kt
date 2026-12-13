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
import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.domain.HomeAIRepository
import com.weathersync.utils.ai.LocalWeatherAI
import com.weathersync.utils.ai.isCompletePlannerExplanation
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong

@RunWith(AndroidJUnit4::class)
class LocalAIComparisonTest {
    private fun planReasons(message: String): List<String> =
        Json.parseToJsonElement(message.substringAfter("JSON:\n")).jsonObject.getValue("choices").jsonArray
            .map { it.jsonObject.getValue("reason").jsonPrimitive.content.trim() }

    @Test fun replayWalkingExplanationsOnCpu() {
        assumeTrue("Device replay is opt-in", InstrumentationRegistry.getArguments().getString("plannerAdviceReplay") == "true")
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
        var calls = 0
        val started = SystemClock.elapsedRealtime()
        val answer = runBlocking {
            ai.plan("walking", Forecast(rows, 2, "Wrocław, Poland"), true) { message ->
                if (message.startsWith("Planner starts=")) calls++
                if (message.startsWith("Planner raw JSON:")) generated += planReasons(message)
                report(message)
            }
        }.text
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
            putString(Instrumentation.REPORT_KEY_STREAMRESULT,
                "\nWalking case elapsedMs=${SystemClock.elapsedRealtime() - started}\n$answer\n")
        })
        assertEquals("The two recurring weather profiles should fit in one conversation", 1, calls)
        // The model must now identify the milder daytime windows from both profiles.
        val allowed = rows.filter { row ->
            LocalDateTime.parse(row.time.value.toString()).hour in 7..20 &&
                row.temp.value == 3.0 && row.precipProb.value == 25.0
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
            assertTrue("The time and measurements must come from the supplied forecast", item.substringBefore('\n') in allowed)
            assertTrue("Expected a complete explanation", isCompletePlannerExplanation(item.substringAfter('\n', ""), "walking"))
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
        assertEquals(3, replies.count { it.startsWith("Planner starts=") })
        assertTrue(replies[0].startsWith("Planner starts=12 final=false"))
        assertTrue(replies[1].startsWith("Planner starts=1 final=false"))
        assertTrue(replies.last().startsWith("Planner starts=2 final=true"))
        assertTrue(plan.firstStart in start..start.plusHours(12))
        val reasons = planReasons(replies.single { it.startsWith("Planner raw JSON:") })
        for (window in plan.text.split("\n\n")) {
            assertTrue(window.substringAfter('\n') in reasons)
            assertTrue(window.substringBefore('\n').endsWith(" · 18.0 °C · 8.0 km/h · 5.0%"))
        }
    }

    @Test fun replayHomeWeatherCasesOnCpu() {
        assumeTrue("Requires an imported model", InstrumentationRegistry.getArguments().getString("homeAdviceReplay") == "true")
        val home = GlobalContext.get().get<HomeAIRepository>()
        val cases = listOf(
            "cold-overcast" to CurrentWeather(locality = "Wrocław, Poland", temp = 36.6, tempUnit = "°F",
                windSpeed = 14.3, windSpeedUnit = "km/h", weatherCode = 3, time = "2026-12-11T14:00"),
            "cold-rain" to CurrentWeather(locality = "Wrocław, Poland", temp = 41.9, tempUnit = "°F",
                windSpeed = 12.6, windSpeedUnit = "km/h", weatherCode = 61, time = "2026-12-10T16:30"),
            "cold-snow" to CurrentWeather(locality = "Wrocław, Poland", temp = 0.7, tempUnit = "°C",
                windSpeed = 6.2, windSpeedUnit = "km/h", weatherCode = 73, time = "2026-12-11T16:20"),
            "warm-clear" to CurrentWeather(locality = "Wrocław, Poland", temp = 28.0, tempUnit = "°C",
                windSpeed = 5.0, windSpeedUnit = "km/h", weatherCode = 0, time = "2026-07-15T14:00"),
            "thunderstorm" to CurrentWeather(locality = "Wrocław, Poland", temp = 18.0, tempUnit = "°C",
                windSpeed = 20.0, windSpeedUnit = "km/h", weatherCode = 95, time = "2026-07-15T14:00")
        )
        fun report(message: String) {
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\n$message\n")
            })
        }
        val failures = mutableListOf<String>()
        val everydayActions = mutableSetOf<String>()
        for ((name, weather) in cases) {
            val started = SystemClock.elapsedRealtime()
            report("Home case=$name. Inspect the generated actions and reasons against this fixed weather.")
            try {
                val replies = mutableSetOf<String>()
                var cardCalls = 0
                val advice = runBlocking {
                    home.generateFreshSuggestions(false, weather, language = "en") { message ->
                        if (message.startsWith("Home raw JSON:")) {
                            cardCalls++
                            replies += Json.parseToJsonElement(message.substringAfter("JSON:\n")).jsonObject
                                .values.map { value ->
                                    val fields = value.jsonObject
                                    val action = fields.getValue("action").jsonPrimitive.content.trim().trimEnd('.', '。', '!', '！')
                                    val reason = fields.getValue("reason").jsonPrimitive.content.trim()
                                    "$action — $reason"
                                }
                        }
                        report(message)
                    }
                }
                val all = advice.recommendedActivities + advice.unrecommendedActivities + advice.whatToBring
                check(cardCalls == 2) { "Expected one conversation per Home card" }
                check(replies.containsAll(all)) { "Home must display the original generated sentences" }
                check(all.distinct().size == 6) { "Expected six different tips" }
                check(all.none { it.contains("strong wind", ignoreCase = true) }) { "Invented strong wind" }
                if (name == "cold-snow") {
                    check(all.none { it.contains("avoid wearing hats", true) }) { "Reversed winter advice" }
                }
                check(advice.recommendedActivities.none { it.startsWith("Take an umbrella", true) })
                everydayActions += advice.recommendedActivities.last().lowercase().substringBefore(" because")
                    .substringBefore(" to ").substringBefore(" since").substringBefore(" as ")
                report("Worth doing now:\n${advice.recommendedActivities.joinToString("\n")}")
                report("Better to avoid:\n${advice.unrecommendedActivities.joinToString("\n")}")
                report("What to wear or bring:\n${advice.whatToBring.joinToString("\n")}")
                assertEquals(listOf(2, 2, 2), listOf(advice.recommendedActivities.size,
                    advice.unrecommendedActivities.size, advice.whatToBring.size))
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                failures.add("$name=${error.javaClass.simpleName}: ${error.message}")
                report("Home case=$name failed: ${error.javaClass.simpleName}: ${error.message}")
            } finally {
                report("Home case=$name elapsedMs=${SystemClock.elapsedRealtime() - started}")
            }
        }
        if (failures.isEmpty()) assertTrue("Same secondary activity across weather types", everydayActions.size >= 3)
        assertTrue("Failed Home cases: ${failures.joinToString()}", failures.isEmpty())
    }

    @Test fun replayRainyHomeOnCpu() {
        assumeTrue("Requires an imported model", InstrumentationRegistry.getArguments().getString("homeAdviceReplay") == "true")
        val home = GlobalContext.get().get<HomeAIRepository>()
        val weather = CurrentWeather(locality = "Wrocław, Poland", temp = 41.9, tempUnit = "°F",
            windSpeed = 12.6, windSpeedUnit = "km/h", weatherCode = 61, time = "2026-12-10T16:30")
        fun report(message: String) {
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\n$message\n")
            })
        }
        report("Running the fixed rainy Home case on CPU. The result appears in this terminal.")
        val advice = runBlocking { home.generateFreshSuggestions(false, weather, language = "en", replayOutput = ::report) }
        assertEquals(listOf(2, 2, 2), listOf(advice.recommendedActivities.size,
            advice.unrecommendedActivities.size, advice.whatToBring.size))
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
            val snapshot = requireNotNull(store.readForecast()) { "First refresh a full-app forecast online" }
            val model = File(context.noBackupFilesDir, "planner.litertlm")
            require(model.isFile) { "Import the model in the full app's Settings first" }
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
            val first = forecast.forecast.first()
            val weather = CurrentWeather(locality = forecast.locality, time = first.time.value.toString(),
                temp = (first.temp.value as Number).toDouble(), tempUnit = first.temp.unit,
                windSpeed = (first.windSpeed.value as Number).toDouble(), windSpeedUnit = first.windSpeed.unit,
                weatherCode = (first.weatherCode.value as Number).toInt())
            val home = GlobalContext.get().get<HomeAIRepository>()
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
                val homeOK = record(trial, "home") {
                    val advice = home.generateFreshSuggestions(false, weather)
                    advice.recommendedActivities.size + advice.unrecommendedActivities.size + advice.whatToBring.size
                }
                success = success && homeOK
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
