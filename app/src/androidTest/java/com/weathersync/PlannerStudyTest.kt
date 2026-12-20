package com.weathersync

import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.features.activityPlanning.data.ForecastValue
import com.weathersync.features.activityPlanning.data.SingleForecast
import com.weathersync.features.activityPlanning.domain.PlanAnswer
import com.weathersync.features.activityPlanning.local.InsufficientMemoryException
import com.weathersync.features.activityPlanning.local.LocalPlannerStore
import com.weathersync.features.activityPlanning.local.VerifiedModelFile
import com.weathersync.features.activityPlanning.presentation.PlanConstraintInput
import com.weathersync.features.activityPlanning.presentation.maxActivityInputLength
import com.weathersync.utils.ai.ConfirmPlanDuration
import com.weathersync.utils.ai.ForecastPlanner
import com.weathersync.utils.ai.ForecastTooDetailed
import com.weathersync.utils.ai.LocalWeatherAI
import com.weathersync.utils.ai.NoForecastWindow
import com.weathersync.utils.ai.NoModelSuggestion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.time.Duration
import java.time.LocalDateTime
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Opt-in replay of synthetic, already normalized hourly rows. Exercises the real form
 * parser, planner, CPU engine and output validation. Never reads the saved forecast.
 * The answer key is used only by the external scorer, not by this instrumentation.
 */
@RunWith(AndroidJUnit4::class)
class PlannerStudyTest {
    private val now = LocalDateTime.of(2026, 12, 14, 0, 0)
    private val modelSha = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"

    @Test fun replay() {
        val args = InstrumentationRegistry.getArguments()
        val revision = args.getString("study").orEmpty()
        assumeTrue("Opt in with -e study <git SHA>", revision.isNotEmpty())
        require(revision.matches(Regex("[a-f0-9]{7,40}")))
        val runId = args.getString("runId") ?: revision
        require(runId.matches(Regex("[A-Za-z0-9_-]{1,64}")))
        val shards = args.getString("shards")?.toInt() ?: 1
        val shard = args.getString("shard")?.toInt() ?: 0
        val repeats = args.getString("repeats")?.toInt() ?: 1
        val contextTokens = args.getString("contextTokens")?.toInt()
            ?: LocalPlannerStore.MODEL_CONTEXT_TOKENS
        val contextOrder = args.getString("contextOrder").orEmpty()
        val avdRamMiB = args.getString("avdRamMiB")?.toInt()
        val requested = args.getString("cases")?.split(',')
        require(shard in 0 until shards && repeats in 1..10)
        require(contextTokens in setOf(1024, 2048, 4096))
        require(contextOrder.split(',').filter { it.isNotBlank() }.map { it.toInt() }.toSet() ==
            setOf(1024, 2048, 4096))
        require(avdRamMiB != null && avdRamMiB > 0)
        require(requested == null || (shards == 1 && requested.distinct().size == requested.size))
        require(!BuildConfig.MULTIPASS_PLANNER) { "Use the default planner settings" }

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = if (args.getString("horizon") == "true") "planner-horizon.json" else "planner-study.json"
        val bytes = instrumentation.context.assets.open(file).use { it.readBytes() }
        val entries = JSONArray(bytes.toString(Charsets.UTF_8))
        val cases = (0 until entries.length()).map { entries.getJSONObject(it) }
        val ids = cases.map { it.getString("id") }
        require(ids.distinct().size == ids.size && ids.all { it.matches(Regex("[A-Z][0-9]{2}")) })
        val selected = if (requested == null) ids.filterIndexed { i, _ -> i % shards == shard } else requested
        require(selected.isNotEmpty() && ids.containsAll(selected))
        val model = File(context.noBackupFilesDir, "planner.litertlm")
        require(model.length() == 2_588_147_712L) { "Import gemma-4-E2B-it.litertlm in Activity Planning first" }
        // Check the actual bytes even if a receipt already exists. Neither verification
        // nor the first receipt creation is charged to individual requests.
        val digest = MessageDigest.getInstance("SHA-256")
        model.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n == -1) break
                digest.update(buffer, 0, n)
            }
        }
        check(digest.digest().hex() == modelSha) { "Unexpected E2B model hash" }
        runBlocking { check(VerifiedModelFile(model).isRecognized()) }
        val report = File(context.noBackupFilesDir, "study-$runId-$shard.jsonl")
        check(report.createNewFile()) { "Report already exists. Pick a new runId" }
        val store = LocalPlannerStore(context, contextTokens)
        val ai = LocalWeatherAI(store, { now })
        val meta = JSONObject().put("kind", "meta").put("app_revision", revision)
            .put("run_id", runId).put("shard", shard).put("shards", shards)
            .put("app_package", context.packageName).put("device", Build.MODEL)
            .put("sdk", Build.VERSION.SDK_INT).put("abi", Build.SUPPORTED_ABIS.first())
            .put("model_sha256", modelSha).put("fixture_sha256", digest.digest(bytes).hex())
            .put("backend", "CPU").put("context_tokens", contextTokens)
            .put("context_order", contextOrder).put("avd_ram_mib", avdRamMiB)
            .put("now", now.toString()).put("case_ids", JSONArray(selected))
            .put("target_count", selected.size * repeats).put("repeats", repeats)
        report.appendText("$meta\n")
        val previous = Locale.getDefault()
        try {
            runBlocking {
                for (iteration in 1..repeats) for (id in selected) {
                    val item = cases[ids.indexOf(id)]
                    val lang = item.getString("lang")
                    require(lang in setOf("en", "pl", "ru"))
                    Locale.setDefault(Locale.forLanguageTag(lang))
                    val row = JSONObject().put("kind", "start").put("id", id).put("repeat", iteration)
                        .put("locale", Locale.getDefault().toLanguageTag())
                    report.appendText("$row\n")
                    Log.i("WeatherSyncStudy", "begin id=$id repeat=$iteration")
                    measure(item, ai, row, contextTokens)
                    row.put("kind", "result")
                    report.appendText("$row\n")
                    Log.i("WeatherSyncStudy", "end id=$id repeat=$iteration status=${row.getString("status")}")
                }
            }
        } finally {
            Locale.setDefault(previous)
        }
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(Locale.ROOT, it) }

    private fun forecast(item: JSONObject): Forecast {
        val days = item.getInt("days")
        val rows = item.getJSONArray("rows")
        require(days in setOf(2, 7) && rows.length() == days * 24)
        return Forecast(List(rows.length()) { i ->
            val values = rows.getJSONObject(i)
            SingleForecast(
                ForecastValue(now.plusHours(i.toLong()).toString(), "iso8601"),
                ForecastValue(values.getDouble("temp"), "°C"), ForecastValue(values.getDouble("humidity"), "%"),
                ForecastValue(values.getDouble("feels"), "°C"), ForecastValue(values.getDouble("wind"), "km/h"),
                ForecastValue(values.getDouble("prob"), "%"), ForecastValue(values.getInt("wmo"), "WMO"),
                ForecastValue(values.getDouble("visibility"), "m"), ForecastValue(values.getDouble("pressure"), "hPa")
            )
        }, days, "Wrocław, Poland")
    }

    private fun PlanAnswer.displayedHours(): List<Long> = text.split("\n\n").map { window ->
        val times = window.substringBefore(" · ").split(" – ").map { LocalDateTime.parse(it.replace(' ', 'T')) }
        if (times.size == 1) 1L else Duration.between(times.first(), times.last()).toHours()
    }

    private suspend fun measure(
        item: JSONObject,
        ai: LocalWeatherAI,
        row: JSONObject,
        contextTokens: Int
    ) = coroutineScope {
        val request = item.getString("request")
        require(request.isNotBlank() && request.length <= maxActivityInputLength)
        val forecast = forecast(item)
        val form = item.getJSONObject("form")
        val limits = requireNotNull(PlanConstraintInput(
            duration = form.optString("hours"),
            wind = form.optString("wind"),
            feelsAbove = form.optString("feels"),
            from = if (form.has("from")) form.getString("from") else null,
            until = if (form.has("until")) form.getString("until") else null
        ).parse(forecast.forecastDays))
        val trace = mutableListOf<String>()
        val traceMs = mutableListOf<Long>()
        val baseline = Debug.getPss()
        val peak = AtomicLong(baseline)
        val sampler = launch(Dispatchers.IO) {
            while (isActive) {
                val sample = Debug.getPss()
                peak.updateAndGet { maxOf(it, sample) }
                delay(200)
            }
        }
        var answer: PlanAnswer? = null
        val started = SystemClock.elapsedRealtime()
        try {
            answer = ai.plan(request, forecast, true, limits) { message ->
                traceMs += SystemClock.elapsedRealtime() - started
                trace += message
            }
            row.put("status", "accepted")
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            row.put("exception", e.javaClass.name).put("status", when (e) {
                is NoForecastWindow -> "no_window"
                is NoModelSuggestion -> "no_suggestion"
                is ConfirmPlanDuration -> "confirm_duration"
                is ForecastTooDetailed -> "too_detailed"
                is InsufficientMemoryException -> {
                    row.put("required_mib", e.requiredMb).put("available_mib", e.availableMb)
                    "insufficient_memory"
                }
                else -> "error"
            })
        } finally {
            row.put("elapsed_ms", SystemClock.elapsedRealtime() - started)
            sampler.cancelAndJoin()
        }
        val day = trace.singleOrNull { it.startsWith("Planner calendar: ") }?.substringAfter(": ")
        row.put("baseline_pss_kib", baseline).put("peak_sampled_pss_kib", peak.get())
            .put("trace", JSONArray(trace)).put("trace_ms", JSONArray(traceMs))
            .put("calendar", day ?: JSONObject.NULL)
            .put("response", answer?.text ?: JSONObject.NULL)
            .put("selected_ids", JSONArray(answer?.selectedIds.orEmpty()))
            .put("selected_hours", JSONArray(answer?.displayedHours().orEmpty()))
            .put("eligible_ids", JSONObject.NULL).put("batches", JSONObject.NULL)
        // Recreate candidate sets AFTER the timed call. Reuse its exact calendar
        // reply, without extra inference or any access to expected outcomes.
        try {
            val planner = ForecastPlanner(request, forecast, now, limits, contextTokens = contextTokens)
            row.put("eligible_ids", JSONArray(planner.batches().flatten()))
            if (day != null) {
                val resolved = planner.forRequest { day }
                row.put("batches", JSONArray(resolved.batches().map { JSONArray(it) }))
            }
        } catch (_: NoForecastWindow) {
            if (row.isNull("eligible_ids")) row.put("eligible_ids", JSONArray())
            row.put("batches", JSONArray())
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            row.put("diagnostic_exception", e.javaClass.name)
        }
        Unit
    }
}
