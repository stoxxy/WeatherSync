package com.weathersync

import android.os.Build
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ResponseFormat
import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.features.activityPlanning.data.ForecastValue
import com.weathersync.features.activityPlanning.data.SingleForecast
import com.weathersync.features.activityPlanning.domain.PlanConstraints
import com.weathersync.features.activityPlanning.local.InsufficientMemoryException
import com.weathersync.features.activityPlanning.local.LocalPlannerStore
import com.weathersync.utils.ai.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** Fixed synthetic inputs only. No account, GPS, Billing, weather provider or saved forecast. */
@OptIn(ExperimentalApi::class)
@RunWith(AndroidJUnit4::class)
class ThesisPilotTest {
    private val languages = listOf("pl", "en", "ru", "es")
    // Keep the original pair IDs so results can be joined to previous runs.
    private val scenarios = listOf("P1", "P2", "P3", "P4")
    private val plannerPairs = 17..32
    private val start = LocalDateTime.parse("2026-12-14T08:00")
    private val now = start.minusMinutes(30)
    private val requests = listOf(
        listOf("Chcę fotografować padający śnieg.", "I want to photograph falling snow.",
            "Хочу фотографировать падающий снег.", "Quiero fotografiar la nieve mientras cae."),
        listOf("Chcę skończyć zdjęcia przed opadami śniegu.", "I want to finish taking photos before it snows.",
            "Хочу закончить съёмку до начала снегопада.", "Quiero terminar de hacer fotos antes de que nieve."),
        listOf("Jazda rowerem przez 2 godziny przy wietrze poniżej 10 km/h przez cały czas.",
            "Cycle for 2 hours with wind below 10 km/h throughout.",
            "Велопрогулка на 2 часа при ветре ниже 10 км/ч на протяжении всей поездки.",
            "Paseo en bicicleta de 2 horas con viento inferior a 10 km/h durante todo el recorrido.")
    )

    private inner class Trial(val pair: Int, val variant: String) {
        val scenario = scenarios[(pair - plannerPairs.first) / languages.size]
        val locale = languages[(pair - plannerPairs.first) % languages.size]
        val calls = JSONArray()
        val data = JSONObject().put("response_id", UUID.randomUUID().toString()).put("pair_id", pair)
            .put("scenario", scenario).put("locale", locale).put("variant", variant).put("calls", calls)

        private suspend fun LocalWeatherAI.ask(engine: Engine, system: String, prompt: String, limit: Int, schema: String): String {
            val call = JSONObject().put("system", system).put("prompt", prompt).put("limit", limit).put("schema", schema)
            calls.put(call)
            val raw = engine.answer(system, prompt, limit, ResponseFormat.json(schema), allowEmpty = true,
                benchmark = { seconds, input, output ->
                    if (seconds.isFinite() && seconds >= 0) call.put("ttft_ms", seconds * 1000)
                    call.put("input_tokens", input).put("output_tokens", output)
                })
            call.put("reply", raw)
            return raw
        }

        suspend fun plan(store: LocalPlannerStore, ai: LocalWeatherAI): String {
            val photo = scenario == "P1" || scenario == "P2"
            val task = requests[when (scenario) { "P1" -> 0; "P2" -> 1; else -> 2 }][languages.indexOf(locale)]
            data.put("task", task)
            val rows = List(8) { i ->
                val snow = photo && i in 4..5
                val wind = if (photo || i == 3 || (i == 4 && scenario == "P3")) 8.0 else 20.0
                SingleForecast(
                    ForecastValue(start.plusHours(i.toLong()).toString(), "iso8601"),
                    ForecastValue(if (photo) -1.0 else 12.0, "°C"), ForecastValue(80.0, "%"),
                    ForecastValue(if (photo) -4.0 else 10.0, "°C"), ForecastValue(wind, "km/h"),
                    ForecastValue(if (snow) 95.0 else 5.0, "%"), ForecastValue(if (snow) 73 else 3, "WMO"),
                    ForecastValue(10000.0, "m"), ForecastValue(1010.0, "hPa")
                )
            }
            val limits = if (photo) PlanConstraints(1) else PlanConstraints(2, 10.0)
            val planner = ForecastPlanner(task, Forecast(rows, 1, "Wrocław, Poland"), now, limits, language = locale)
            val full = planner.batches().single()
            val expected = when (scenario) {
                "P3" -> listOf(3)
                "P4" -> emptyList()
                else -> (0..7).toList()
            }
            data.put("eligible_ids", JSONArray(full))
            check(full == expected && full.isNotEmpty()) { "Unexpected eligible starts" }
            val ids = if (variant == "full") full else full.filterIndexed { index, _ -> index % 2 == 0 }
            data.put("first_eligible_id", full.first()).put("presented_ids", JSONArray(ids))
            val answer = store.withTextEngine { engine ->
                planner.generate(listOf(ids), true, { now }) { q ->
                    check(q.final)
                    val schema = q.schema()
                    q.parse(ai.ask(engine, q.instructions, q.prompt, q.outputTokens, schema))
                }
            }
            val selected = answer.selectedIds
            data.put("earliest_selected_start", answer.firstStart.toString())
                .put("selected_ids", JSONArray(selected))
            if (photo) {
                val expectedIds = if (scenario == "P1") 4..5 else 0..3
                data.put("all_starts_match_goal", selected.isNotEmpty() && selected.all { it in expectedIds })
            }
            if (scenario == "P3") data.put("constraint_violation", answer.firstStart != start.plusHours(3))
            return answer.text
        }
    }

    @Test fun pairedCpuReplay() {
        val args = InstrumentationRegistry.getArguments()
        val revision = args.getString("thesisPilot").orEmpty()
        assumeTrue("Opt in with -e thesisPilot <git SHA>", revision.isNotEmpty())
        require(revision.matches(Regex("[a-f0-9]{7,40}")))
        val selected = args.getString("pair")?.toInt()
        require(selected == null || selected in plannerPairs)
        val smokePL = args.getString("smokePL") == "true"
        require(!smokePL || selected == null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = context.noBackupFilesDir
        val model = File(dir, "planner.litertlm")
        require(model.isFile) { "Import the model on the activity planning screen" }
        val digest = MessageDigest.getInstance("SHA-256")
        model.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        val report = File.createTempFile("pilot-", ".jsonl", dir)
        report.writeText(JSONObject().put("fixture", "short-v1").put("app_revision", revision)
            .put("device", Build.MODEL).put("sdk", Build.VERSION.SDK_INT)
            .put("model_sha256", digest.digest().joinToString("") { "%02x".format(it) }).toString() + "\n")
        val blind = mutableListOf<JSONObject>()
        val store = LocalPlannerStore(context)
        val ai = LocalWeatherAI(store)
        runBlocking {
            for (p in plannerPairs) {
                if (selected != null && selected != p) continue
                if (smokePL && p !in setOf(17, 21, 25, 29)) continue
                val variants = listOf("reduced", "full")
                val reverse = ((p - 1) / 4 + (p - 1) % 4) % 2 == 1
                for ((index, variant) in (if (reverse) variants.reversed() else variants).withIndex()) {
                    val trial = Trial(p, variant)
                    val row = trial.data.put("order", index + 1)
                    report.appendText(row.put("status", "started").toString() + "\n")
                    val peak = AtomicLong(Debug.getPss())
                    val sampler = launch(Dispatchers.IO) {
                        while (isActive) {
                            val sample = Debug.getPss()
                            peak.updateAndGet { maxOf(it, sample) }
                            delay(200)
                        }
                    }
                    val t0 = SystemClock.elapsedRealtime()
                    try {
                        val response = trial.plan(store, ai)
                        row.put("status", "accepted").put("response", response)
                    } catch (e: NoForecastWindow) {
                        row.put("eligible_ids", JSONArray())
                        row.put("status", if (trial.scenario == "P4") "no_window" else "unexpected_no_window")
                        if (trial.scenario != "P4" || trial.calls.length() != 0) throw e
                    } catch (e: Exception) {
                        row.put("status", e.javaClass.simpleName)
                        if (e is CancellationException || e is InsufficientMemoryException ||
                            e.cause is OutOfMemoryError || (e is IllegalStateException && e !is NoModelSuggestion)) throw e
                    } finally {
                        row.put("end_ms", SystemClock.elapsedRealtime() - t0)
                        withContext(NonCancellable) { sampler.cancelAndJoin() }
                        row.put("peak_sampled_pss_kib", peak.get())
                        report.appendText(row.toString() + "\n")
                        blind += JSONObject(row, arrayOf("response_id", "locale", "scenario", "task", "response"))
                    }
                }
            }
        }
        File(dir, report.nameWithoutExtension + "-blind.jsonl").writeText(blind.shuffled().joinToString("\n", postfix = "\n"))
    }
}
