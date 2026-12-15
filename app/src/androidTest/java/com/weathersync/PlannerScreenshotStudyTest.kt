package com.weathersync

import android.graphics.Bitmap
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.features.activityPlanning.data.ForecastUnits
import com.weathersync.features.activityPlanning.data.ForecastValue
import com.weathersync.features.activityPlanning.data.Hourly
import com.weathersync.features.activityPlanning.data.OpenMeteoForecast
import com.weathersync.features.activityPlanning.data.SingleForecast
import com.weathersync.features.activityPlanning.domain.PlanAnswer
import com.weathersync.features.activityPlanning.local.InsufficientMemoryException
import com.weathersync.features.activityPlanning.local.LocalPlannerStore
import com.weathersync.features.activityPlanning.local.SavedForecast
import com.weathersync.features.activityPlanning.local.VerifiedModelFile
import com.weathersync.features.activityPlanning.presentation.ActivityPlanningUIState
import com.weathersync.features.activityPlanning.presentation.PlanConstraintInput
import com.weathersync.features.activityPlanning.presentation.PlannerError
import com.weathersync.features.activityPlanning.presentation.PlannerOperation
import com.weathersync.features.activityPlanning.presentation.maxActivityInputLength
import com.weathersync.features.activityPlanning.presentation.ui.ActivityPlanningScreenContent
import com.weathersync.ui.theme.WeatherSyncTheme
import com.weathersync.utils.ai.ConfirmPlanDuration
import com.weathersync.utils.ai.ForecastTooDetailed
import com.weathersync.utils.ai.LocalWeatherAI
import com.weathersync.utils.ai.NoForecastWindow
import com.weathersync.utils.ai.NoModelSuggestion
import java.io.File
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opt-in thesis run that executes the real local planner and saves the current UI for
 * each synthetic scenario. The screenshots are evidence of this run, not golden tests.
 */
@RunWith(AndroidJUnit4::class)
class PlannerScreenshotStudyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val defaultNow = LocalDateTime.of(2026, 12, 14, 0, 0)
    private val modelSha = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"
    private val screenState = mutableStateOf(ActivityPlanningUIState())

    @Test fun replayAndCapture() {
        val args = InstrumentationRegistry.getArguments()
        val revision = args.getString("study").orEmpty()
        assumeTrue("Opt in with -e study <git SHA>", revision.isNotEmpty())
        require(revision.matches(Regex("[a-f0-9]{7,40}")))
        val runId = args.getString("runId") ?: revision
        require(runId.matches(Regex("[A-Za-z0-9_-]{1,64}")))
        val shards = args.getString("shards")?.toInt() ?: 1
        val shard = args.getString("shard")?.toInt() ?: 0
        require(shard in 0 until shards)

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val horizon = args.getString("horizon") == "true"
        val fixture = if (horizon) "planner-horizon.json" else "planner-study.json"
        val bytes = instrumentation.context.assets.open(fixture).use { it.readBytes() }
        val fixtureSha = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
        val entries = JSONArray(bytes.toString(Charsets.UTF_8))
        val cases = (0 until entries.length()).map { entries.getJSONObject(it) }
        val selected = cases.filterIndexed { index, _ -> index % shards == shard }
        require(selected.isNotEmpty())

        val model = File(context.noBackupFilesDir, "planner.litertlm")
        require(model.length() == 2_588_147_712L) { "Missing pinned Gemma 4 E2B model" }
        val digest = MessageDigest.getInstance("SHA-256")
        model.inputStream().use { input ->
            val buffer = ByteArray(65_536)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                digest.update(buffer, 0, count)
            }
        }
        check(digest.digest().hex() == modelSha) { "Unexpected E2B model hash" }
        runBlocking { check(VerifiedModelFile(model).isRecognized()) }

        val previousTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Warsaw"))
        check(ZoneId.systemDefault().id == "Europe/Warsaw")

        compose.setContent {
            WeatherSyncTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize()) {
                    ActivityPlanningScreenContent(
                        state = screenState.value,
                        denied = false,
                        onImport = {},
                        onRefresh = {},
                        onInput = {},
                        onLimits = {},
                        onGenerate = {},
                        onCancel = {}
                    )
                }
            }
        }

        val report = File(context.noBackupFilesDir, "screens-$runId.jsonl")
        check(report.createNewFile()) { "Report already exists. Pick a new runId" }
        val metrics = context.resources.displayMetrics
        report.appendText(
            JSONObject().put("kind", "meta").put("app_revision", revision)
                .put("run_id", runId).put("fixture", fixture).put("shard", shard).put("shards", shards)
                .put("workflow_run_id", args.getString("workflowRunId") ?: JSONObject.NULL)
                .put("app_package", context.packageName).put("device", Build.MODEL)
                .put("sdk", Build.VERSION.SDK_INT).put("abi", Build.SUPPORTED_ABIS.first())
                .put("screen_px", "${metrics.widthPixels}x${metrics.heightPixels}")
                .put("density_dpi", metrics.densityDpi)
                .put("ui_locale", context.resources.configuration.locales[0].toLanguageTag())
                .put("system_time_zone", TimeZone.getDefault().id).put("forecast_zone", "Europe/Warsaw")
                .put("default_test_clock", defaultNow.toString())
                .put("model_sha256", modelSha).put("fixture_sha256", fixtureSha)
                .put("scenario_count", selected.size)
                .put("rendering", "Actual planner outcome rendered by ActivityPlanningScreenContent; ViewModel bypassed")
                .toString() + "\n"
        )

        val store = LocalPlannerStore(context)
        val previous = Locale.getDefault()
        var infrastructureFailed = false
        try {
            runBlocking {
                for (item in selected) {
                    val id = item.getString("id")
                    val language = item.getString("lang")
                    require(language in setOf("en", "pl", "ru"))
                    Locale.setDefault(Locale.forLanguageTag(language))
                    val scenarioNow = item.optString("now").takeIf { it.isNotBlank() }
                        ?.let { LocalDateTime.parse(it) } ?: defaultNow
                    val ai = LocalWeatherAI(store, { scenarioNow })
                    val input = constraints(item)
                    val base = ActivityPlanningUIState(
                        activity = item.getString("request"),
                        constraints = input,
                        hasModel = true,
                        forecast = snapshot(item, scenarioNow)
                    )
                    show(base.copy(operation = PlannerOperation.GENERATE))
                    val pending = async(Dispatchers.Default) { measure(item, ai, scenarioNow) }
                    delay(250)
                    val generating = if (!pending.isCompleted) {
                        val name = "$runId-$id-generating.png"
                        capture("ActivityPlannerProgress", name)
                        if (pending.isCompleted) {
                            check(File(context.noBackupFilesDir, name).delete())
                            null
                        } else name
                    } else null
                    val outcome = pending.await()
                    val finalState = if (outcome.answer != null) {
                        base.copy(result = outcome.answer.text, firstStart = outcome.answer.firstStart)
                    } else {
                        base.copy(error = outcome.error ?: PlannerError.GENERATION_FAILED)
                    }
                    show(finalState)
                    val suffix = if (outcome.answer == null) "error" else "result"
                    val result = "$runId-$id-$suffix.png"
                    capture(if (outcome.answer == null) "PlannerError" else "PlanResult", result)
                    val expectedIds = (0 until item.getJSONArray("expected").length())
                        .map { item.getJSONArray("expected").getInt(it) }.toSet()
                    val selectedIds = outcome.answer?.selectedIds.orEmpty()
                    val selectionCriterionMet = if (expectedIds.isEmpty()) {
                        outcome.status == "no_window"
                    } else {
                        selectedIds.isNotEmpty() && selectedIds.all { it in expectedIds }
                    }
                    val row = JSONObject().put("kind", "result").put("id", id)
                        .put("request_locale", Locale.getDefault().toLanguageTag())
                        .put("request", item.getString("request"))
                        .put("test_clock", scenarioNow.toString())
                        .put("forecast_start", forecastStart(item, scenarioNow).toString())
                        .put("days", item.getInt("days")).put("form", item.getJSONObject("form"))
                        .put("calendar_expectation", item.getString("calendar"))
                        .put("criterion", item.getString("criterion"))
                        .put("expected_ids", item.getJSONArray("expected"))
                        .put("status", outcome.status).put("elapsed_ms", outcome.elapsedMs)
                        .put("selection_criterion_met", selectionCriterionMet)
                        .put("baseline_pss_kib", outcome.baselinePssKib)
                        .put("peak_sampled_pss_kib", outcome.peakPssKib)
                        .put("response", outcome.answer?.text ?: JSONObject.NULL)
                        .put("selected_ids", JSONArray(selectedIds))
                        .put("generating_screenshot", generating ?: JSONObject.NULL)
                        .put("result_screenshot", result)
                    outcome.exception?.let { row.put("exception", it) }
                    report.appendText("$row\n")
                    infrastructureFailed = infrastructureFailed || outcome.status == "error"
                }
            }
        } finally {
            Locale.setDefault(previous)
            TimeZone.setDefault(previousTimeZone)
        }
        check(!infrastructureFailed) { "At least one scenario ended with an unexpected infrastructure error" }
    }

    private fun show(value: ActivityPlanningUIState) {
        compose.runOnIdle { screenState.value = value }
        compose.waitForIdle()
    }

    private fun capture(tag: String, name: String) {
        compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        compose.waitForIdle()
        // The semantics tree may already expose the new node while RenderThread still
        // presents the preceding frame to UiAutomation. Wait for several display frames
        // so the system screenshot corresponds to the state asserted above.
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        SystemClock.sleep(500)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, name)
            .outputStream().use { output -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) }
        bitmap.recycle()
    }

    private fun constraints(item: JSONObject): PlanConstraintInput {
        val form = item.getJSONObject("form")
        return PlanConstraintInput(
            duration = form.optString("hours"),
            wind = form.optString("wind"),
            feelsAbove = form.optString("feels"),
            from = if (form.has("from")) form.getString("from") else null,
            until = if (form.has("until")) form.getString("until") else null
        )
    }

    private fun snapshot(item: JSONObject, scenarioNow: LocalDateTime): SavedForecast {
        val units = ForecastUnits("iso8601", "°C", "%", "°C", "km/h", "%", "WMO", "m", "hPa")
        val hourly = Hourly(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(),
            emptyList(), emptyList(), emptyList())
        return SavedForecast(
            data = OpenMeteoForecast(units, hourly, displayZone = "Europe/Warsaw"),
            locality = "Wrocław, Poland",
            zone = "Europe/Warsaw",
            fetchedAt = scenarioNow.atZone(ZoneId.of("Europe/Warsaw")).toInstant(),
            days = item.getInt("days")
        )
    }

    private fun forecastStart(item: JSONObject, scenarioNow: LocalDateTime): LocalDateTime =
        item.optString("start").takeIf { it.isNotBlank() }?.let { LocalDateTime.parse(it) } ?: scenarioNow

    private fun forecast(item: JSONObject, scenarioNow: LocalDateTime): Forecast {
        val days = item.getInt("days")
        val rows = item.getJSONArray("rows")
        val start = forecastStart(item, scenarioNow)
        require(days in setOf(2, 7) && rows.length() == days * 24)
        return Forecast(List(rows.length()) { index ->
            val values = rows.getJSONObject(index)
            SingleForecast(
                ForecastValue(start.plusHours(index.toLong()).toString(), "iso8601"),
                ForecastValue(values.getDouble("temp"), "°C"),
                ForecastValue(values.getDouble("humidity"), "%"),
                ForecastValue(values.getDouble("feels"), "°C"),
                ForecastValue(values.getDouble("wind"), "km/h"),
                ForecastValue(values.getDouble("prob"), "%"),
                ForecastValue(values.getInt("wmo"), "WMO"),
                ForecastValue(values.getDouble("visibility"), "m"),
                ForecastValue(values.getDouble("pressure"), "hPa")
            )
        }, days, "Wrocław, Poland")
    }

    private suspend fun measure(
        item: JSONObject,
        ai: LocalWeatherAI,
        scenarioNow: LocalDateTime
    ): Outcome = coroutineScope {
        val request = item.getString("request")
        require(request.isNotBlank() && request.length <= maxActivityInputLength)
        val forecast = forecast(item, scenarioNow)
        val limits = requireNotNull(constraints(item).parse(forecast.forecastDays))
        val baseline = Debug.getPss()
        val peak = AtomicLong(baseline)
        val sampler = launch(Dispatchers.IO) {
            while (isActive) {
                peak.updateAndGet { maxOf(it, Debug.getPss()) }
                delay(200)
            }
        }
        var answer: PlanAnswer? = null
        var error: PlannerError? = null
        var status = "answer"
        var exception: String? = null
        val started = SystemClock.elapsedRealtime()
        try {
            answer = ai.plan(request, forecast, true, limits)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            exception = e.javaClass.name
            when (e) {
                is NoForecastWindow -> { status = "no_window"; error = PlannerError.NO_WINDOW }
                is NoModelSuggestion -> { status = "no_suggestion"; error = PlannerError.NO_SUGGESTION }
                is ConfirmPlanDuration -> { status = "confirm_duration"; error = PlannerError.CONFIRM_DURATION }
                is ForecastTooDetailed -> { status = "too_detailed"; error = PlannerError.TOO_DETAILED }
                is InsufficientMemoryException -> { status = "insufficient_memory"; error = PlannerError.MEMORY }
                else -> { status = "error"; error = PlannerError.GENERATION_FAILED }
            }
        } finally {
            sampler.cancelAndJoin()
        }
        Outcome(answer, error, status, SystemClock.elapsedRealtime() - started, exception, baseline, peak.get())
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(Locale.ROOT, it) }

    private data class Outcome(
        val answer: PlanAnswer?,
        val error: PlannerError?,
        val status: String,
        val elapsedMs: Long,
        val exception: String?,
        val baselinePssKib: Long,
        val peakPssKib: Long
    )
}
