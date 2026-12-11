package com.weathersync.utils.ai

import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.features.activityPlanning.local.LocalPlannerStore
import com.weathersync.features.home.domain.HomeAdviceContract
import com.weathersync.features.home.domain.HomeAdviceReview
import com.weathersync.features.home.domain.AdviceProblem
import com.weathersync.features.home.domain.HomeTip
import com.weathersync.features.home.domain.InvalidHomeAdvice
import com.weathersync.utils.ai.data.GenerationOptions
import com.weathersync.utils.weather.weatherCodeToDescription
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

internal fun localErrorResource(error: Exception, fallback: Int): Int = when (error) {
    is com.weathersync.utils.weather.WeatherLocationException -> error.problem.messageId
    is com.weathersync.features.activityPlanning.local.MissingLocalModel -> com.weathersync.R.string.local_model_setup
    is com.weathersync.features.activityPlanning.local.InsufficientMemoryException -> com.weathersync.R.string.local_memory_error
    else -> fallback
}

@OptIn(ExperimentalApi::class)
internal class LocalWeatherAI(
    private val store: LocalPlannerStore,
    private val nowAtRequest: () -> LocalDateTime = LocalDateTime::now,
    private val multipass: Boolean = com.weathersync.BuildConfig.MULTIPASS_PLANNER
) : AIClient {
    private val priority = InferencePriority()

    override suspend fun generate(generationOptions: GenerationOptions): String = priority.home {
        store.withTextEngine { engine ->
            generateLocalHomeAdvice(generationOptions, onRetry = { diagnostic ->
                if (com.weathersync.BuildConfig.DEBUG) android.util.Log.w("WeatherSyncAI", diagnostic)
            }) { instructions, prompt, limit -> engine.answer(instructions, prompt, limit, allowEmpty = true) }
        }
    }

    suspend fun plan(
        activity: String,
        forecast: Forecast,
        use24h: Boolean,
        replayOutput: ((String) -> Unit)? = null
    ): String = priority.plan {
        generatePlan(activity, forecast, use24h, replayOutput)
    }

    private suspend fun generatePlan(
        activity: String,
        forecast: Forecast,
        use24h: Boolean,
        replayOutput: ((String) -> Unit)?
    ): String {
        require(activity.isNotBlank() && forecast.forecast.isNotEmpty())
        val rows = forecast.forecast
        val now = nowAtRequest()
        val formatter = DateTimeFormatter.ofPattern(if (use24h) "yyyy-MM-dd HH:mm" else "yyyy-MM-dd hh:mm a")
        val times = rows.map { LocalDateTime.parse(it.time.value.toString()) }
        require(times.any { it >= now }) { "Forecast has expired" }
        val duration = durationHours(activity)
        val valid = rows.indices.filter { rows[it].usable() }.toSet()
        val starts = requestedHours(activity, now, times).filter { start ->
            duration <= rows.size - start && (0 until duration).all { offset ->
                start + offset in valid && times[start + offset] == times[start].plusHours(offset.toLong())
            }
        }
        val walking = WalkingForecast.create(activity, starts, times, rows, duration)
        val candidates = walking?.candidates ?: starts
        if (walking != null && candidates.isEmpty()) return walking.unavailable(starts.isEmpty())
        val heading = "Local time: ${now.withSecond(0).withNano(0)}. Place: ${forecast.locality}. Request: $activity"
        val unit = rows.first()
        val factorNames = listOf("temperature (${unit.temp.unit})", "wind (${unit.windSpeed.unit})",
            "precipitation chance (%)", "humidity (%)", "conditions", "visibility (${unit.visibility.unit})")
        val columns = "id,start hour," + factorNames.joinToString(",")
        fun factors(i: Int): List<String> {
            val window = rows.subList(i, i + duration)
            fun span(values: List<Number>): String {
                val low = values.minOf { it.toDouble() }
                val high = values.maxOf { it.toDouble() }
                return if (low == high) low.toString() else "$low..$high"
            }
            val conditions = window.map { weatherCodeToDescription((it.weatherCode.value as Number).toInt()) }.distinct()
            return listOf(span(window.map { it.temp.value as Number }),
                span(window.map { it.windSpeed.value as Number }), span(window.map { it.precipProb.value as Number }),
                span(window.map { it.humidity.value as Number }), conditions.joinToString("/"),
                span(window.map { it.visibility.value as Number }))
        }
        fun describe(i: Int): String = (listOf(i.toString(), times[i].toLocalTime().toString()) + factors(i)).joinToString(",")
        fun table(ids: List<Int>) = ids.groupBy { times[it].toLocalDate() }.entries.joinToString("\n") { (day, indices) ->
            indices.joinToString("\n", prefix = "$day\n") { i ->
                describe(i)
            }
        }
        return store.withTextEngine { engine ->
            fun render(item: ExplainedHour): String {
                val id = item.id
                val w = rows[id]
                val end = if (duration > 1) " – " + times[id].plusHours(duration.toLong()).format(formatter) else ""
                return "${times[id].format(formatter)}$end · ${w.temp.value} ${w.temp.unit} · ${w.windSpeed.value} ${w.windSpeed.unit} · ${w.precipProb.value}${w.precipProb.unit}\n${item.reason}"
            }
            val selectionInstructions = if (walking != null) {
                "Choose up to three distinct starts for this walk. Prefer mild, dry, calm hours and spread similar options across the days. " +
                    "Return only comma-separated IDs or NONE if unsuitable."
            } else "Select up to three distinct best hours for the request. " +
                "For a broad request give 2-3 suitable starts if available. Respect exact date, time, duration and place. " +
                "Return INVALID for an unintelligible activity, illegal activity or a different requested location. " +
                "Return NONE if these hours do not suit the request. Otherwise return only IDs separated by commas."
            val preface = "$heading\nWindow hours: $duration\n$columns\n"
            suspend fun shortlist(ids: List<Int>): List<Int> {
                val alternatives = ids.joinToString("|")
                val outcomes = if (walking == null) "INVALID|NONE" else "NONE"
                val pattern = "$outcomes|($alternatives)(,($alternatives)){0,2}"
                val answer = engine.answer(
                    selectionInstructions, preface + table(ids), 24, ResponseFormat.regex(pattern)
                )
                replayOutput?.invoke("Planner selection reply:\n$answer")
                if (answer == "INVALID") throw InvalidActivity()
                return parseForecastSelection(answer, ids)
            }
            val chosen = try {
                when {
                    candidates.isEmpty() -> emptyList()
                    multipass -> rankForecastHours(candidates, ::shortlist)
                    else -> {
                        // Reserve context for the chat template, Unicode requests and the answer.
                        var ids = compactHours(candidates, times, rows)
                        val minimum = candidates.distinctBy { times[it].toLocalDate() }.size.coerceAtMost(ids.size)
                        while (ids.size > minimum &&
                            (selectionInstructions + preface + table(ids)).toByteArray().size > 816) {
                            ids = compactHours(candidates, times, rows, ids.size - 1)
                        }
                        shortlist(ids)
                    }
                }
            } catch (_: InvalidActivity) {
                return@withTextEngine ""
            }
            if (chosen.isEmpty()) {
                if (walking != null) return@withTextEngine walking.unavailable(noRecords = false)
                val message = if (starts.isEmpty()) "No hourly record falls within the requested time window."
                    else "No suitable hour was found for this activity in the available forecast."
                engine.answer("Translate this message into the request's language. Output just the translated message: $message", heading, 64)
            } else {
                val windows = chosen.associateWith { id -> PlannerConditions(rows.subList(id, id + duration)) }
                explainSelectedForecastHours(chosen, activity, supported = { id, reason ->
                    windows.getValue(id).supports(reason)
                }) { id, repairing ->
                    val conditions = factorNames.zip(factors(id)).joinToString("\n") { (name, value) -> "$name: $value" }
                    val reason = engine.answer(
                        windows.getValue(id).instructions(chosen.indexOf(id), repairing),
                        "Activity: $activity\n$conditions", 64, allowEmpty = true
                    )
                    replayOutput?.invoke("Planner window=$id repair=$repairing reply:\n$reason")
                    reason
                }.joinToString("\n\n", transform = ::render)
            }
        }
    }

    private class InvalidActivity : Exception()

    private suspend fun Engine.answer(
        system: String, prompt: String, limit: Int, format: ResponseFormat? = null, allowEmpty: Boolean = false
    ): String {
        currentCoroutineContext().ensureActive()
        val config = ConversationConfig(
            systemInstruction = Contents.of(system),
            samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
            maxOutputToken = limit,
            thinkingConfig = ThinkingConfig(enableThinking = false),
            enableResponseFormat = format != null
        )
        return createConversation(config).use { conversation ->
            val done = CompletableDeferred<String>()
            val chunks = StringBuilder()
            conversation.sendMessageAsync(prompt, object : MessageCallback {
                override fun onMessage(message: Message) { chunks.append(message.toString()) }
                override fun onDone() { done.complete(chunks.toString()) }
                override fun onError(throwable: Throwable) { done.completeExceptionally(throwable) }
            }, responseFormat = format)
            val message = try {
                done.await()
            } catch (cancelled: CancellationException) {
                if (!done.isCompleted) {
                    conversation.cancelProcess()
                    // JNI owns the conversation until the final callback.
                    withContext(NonCancellable) { done.join() }
                }
                throw cancelled
            }
            if (com.weathersync.BuildConfig.DEBUG) {
                val metrics = conversation.getBenchmarkInfo()
                android.util.Log.i("WeatherSyncAI", "firstTokenSec=${metrics.timeToFirstTokenInSecond} " +
                    "inputTokens=${metrics.lastPrefillTokenCount} outputTokens=${metrics.lastDecodeTokenCount}")
            }
            message.trim().also { require(allowEmpty || it.isNotBlank()) { "The local model returned empty text" } }
        }
    }
}

internal suspend fun generateLocalHomeAdvice(
    options: GenerationOptions,
    onRetry: (String) -> Unit,
    answer: suspend (String, String, Int) -> String
): String {
    val contract = HomeAdviceContract(options.language, options.homeWeather)
    val limit = minOf(64, options.maxOutputTokens / HomeTip.entries.size)
    require(limit > 0) { "The Home token budget must allow one sentence per role" }
    val accepted = mutableMapOf<HomeTip, String>()
    val issues = mutableMapOf<HomeTip, String>()
    var usedRepair = false

    suspend fun sentence(tip: HomeTip, instructions: String, attempt: String): String {
        val raw = try {
            answer(instructions, options.prompt, limit)
        } catch (e: Exception) {
            if (e is CancellationException || accepted.isEmpty()) throw e
            throw InvalidHomeAdvice(AdviceProblem.INCOMPLETE, "${tip.key}_engine=${e.javaClass.simpleName}",
                HomeAdviceReview(accepted, issues).suggestions()).apply { initCause(e) }
        }
        options.replayOutput?.invoke("${tip.key} $attempt reply:\n$raw")
        return raw
    }

    for (tip in HomeTip.entries) {
        currentCoroutineContext().ensureActive()
        var reviewed = contract.reviewSentence(tip, sentence(tip, contract.instructionsFor(tip), "first"), accepted)
        val issue = reviewed.issues[tip]
        if (issue != null && !usedRepair) {
            currentCoroutineContext().ensureActive()
            usedRepair = true
            val report = "home format=sentence-repair field=${tip.key} issue=$issue"
            onRetry(report)
            options.replayOutput?.invoke(report)
            reviewed = contract.reviewSentence(tip,
                sentence(tip, contract.repairInstructions(tip, issue), "repair"), accepted)
        }
        accepted.clear()
        accepted.putAll(reviewed.accepted)
        reviewed.issues[tip]?.let { issues[tip] = it }
    }
    currentCoroutineContext().ensureActive()
    return Json.encodeToString(HomeAdviceReview(accepted, issues).requireComplete())
}
