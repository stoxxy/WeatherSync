package com.weathersync

import android.app.Instrumentation
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.weathersync.features.activityPlanning.data.toForecast
import com.weathersync.features.activityPlanning.local.LocalPlannerStore
import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.domain.HomeAIRepository
import com.weathersync.utils.ai.LocalWeatherAI
import kotlinx.coroutines.*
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
                    val plannerOK = record(trial, if (multipass) "multipass" else "compact") {
                        val answer = ai.plan("walking", forecast, true)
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
