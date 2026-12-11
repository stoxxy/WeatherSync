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
            }) { instructions, prompt, limit, format -> engine.answer(instructions, prompt, limit, format, allowEmpty = true) }
        }
    }

    suspend fun plan(activity: String, forecast: Forecast, use24h: Boolean): String = priority.plan {
        generatePlan(activity, forecast, use24h)
    }

    private suspend fun generatePlan(activity: String, forecast: Forecast, use24h: Boolean): String {
        require(activity.isNotBlank() && forecast.forecast.isNotEmpty())
        val rows = forecast.forecast
        val now = nowAtRequest()
        val formatter = DateTimeFormatter.ofPattern(if (use24h) "yyyy-MM-dd HH:mm" else "yyyy-MM-dd hh:mm a")
        val times = rows.map { LocalDateTime.parse(it.time.value.toString()) }
        require(times.any { it >= now }) { "Forecast has expired" }
        val duration = durationHours(activity)
        val valid = rows.indices.filter { rows[it].usable() }.toSet()
        val candidates = requestedHours(activity, now, times).filter { start ->
            duration <= rows.size - start && (0 until duration).all { offset ->
                start + offset in valid && times[start + offset] == times[start].plusHours(offset.toLong())
            }
        }
        val heading = "Local time: ${now.withSecond(0).withNano(0)}. Place: ${forecast.locality}. Request: $activity"
        val unit = rows.first()
        val columns = "id,start hour,temp(${unit.temp.unit}),wind(${unit.windSpeed.unit}),precipitation chance %,humidity %,conditions,visibility(${unit.visibility.unit})"
        fun describe(i: Int): String {
            val window = rows.subList(i, i + duration)
            fun span(values: List<Number>): String {
                val low = values.minOf { it.toDouble() }
                val high = values.maxOf { it.toDouble() }
                return if (low == high) low.toString() else "$low..$high"
            }
            val conditions = window.map { weatherCodeToDescription((it.weatherCode.value as Number).toInt()) }.distinct()
            return listOf(i, times[i].toLocalTime(), span(window.map { it.temp.value as Number }),
                span(window.map { it.windSpeed.value as Number }), span(window.map { it.precipProb.value as Number }),
                span(window.map { it.humidity.value as Number }), conditions.joinToString("/"),
                span(window.map { it.visibility.value as Number })).joinToString(",")
        }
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
            if (!multipass && candidates.isNotEmpty()) {
                // Keep a reserve for the chat template, Unicode requests and the answer.
                // UTF-8 bytes give a conservative sizing heuristic without a second prefill.
                val directive = "Select up to three distinct suitable starts. For a broad request give 2-3 if available. " +
                    "Respect time, duration and place. Each line: id|one complete sentence explaining why the supplied weather suits the activity, in the request language. " +
                    "Describe actual conditions qualitatively. An activity name or weather label alone is not an explanation. " +
                    "INVALID for an unintelligible request or wrong place. NONE|one complete explanation if no suitable start."
                val preface = "$heading\nWindow hours: $duration\n$columns\n"
                var ids = compactHours(candidates, times, rows)
                var prompt = preface + table(ids)
                val minimum = candidates.distinctBy { times[it].toLocalDate() }.size.coerceAtMost(ids.size)
                while (ids.size > minimum && (directive + prompt).toByteArray().size > 816) {
                    ids = compactHours(candidates, times, rows, ids.size - 1)
                    prompt = preface + table(ids)
                }
                val choices = ids.joinToString("|")
                val line = "($choices)\\|[^\\r\\n|]+"
                val reply = engine.answer(
                    directive, prompt, 144,
                    ResponseFormat.regex("INVALID|NONE\\|[^\\r\\n|]+|$line(\\n$line){0,2}")
                )
                return@withTextEngine when {
                    reply == "INVALID" -> ""
                    reply.startsWith("NONE|") -> reply.substringAfter('|').trim().also { require(it.isNotBlank()) }
                    else -> validatePlannerExplanations(reply, ids, activity) { incomplete ->
                        val retryIds = incomplete.map { it.id }
                        val retryLine = "(${retryIds.joinToString("|")})\\|[^\\r\\n|]+"
                        engine.answer(
                            "Explain each supplied start in one complete sentence in the request language. " +
                                "Link the actual weather to the requested activity. Use only these rows. " +
                                "Return every supplied ID exactly once as id|sentence. Do not repeat just the activity or weather label.",
                            "$preface${table(retryIds)}", 144,
                            ResponseFormat.regex("$retryLine(\\n$retryLine){0,2}")
                        )
                    }.joinToString("\n\n", transform = ::render)
                }
            }
            suspend fun shortlist(ids: List<Int>): List<Int> {
                val alternatives = ids.joinToString("|")
                val pattern = "INVALID|NONE|($alternatives)(,($alternatives)){0,2}"
                val answer = engine.answer(
                    "Select up to three distinct best hours for the request. Respect exact date, time and place. " +
                        "Return INVALID for an unintelligible activity, illegal activity or a different requested location. " +
                        "Return NONE if these hours do not suit the request. Otherwise return only IDs separated by commas.",
                    "$heading\n$columns\n${table(ids)}", 24, ResponseFormat.regex(pattern)
                )
                if (answer == "INVALID") throw InvalidActivity()
                return parseForecastSelection(answer, ids)
            }
            val chosen = try {
                rankForecastHours(candidates, ::shortlist)
            } catch (_: InvalidActivity) {
                return@withTextEngine ""
            }
            if (chosen.isEmpty()) {
                val message = if (candidates.isEmpty()) "No hourly record falls within the requested time window."
                    else "No suitable hour was found for this activity in the available forecast."
                engine.answer("Translate this message into the request's language. Output just the translated message: $message", heading, 64)
            } else {
                chosen.map { id ->
                    val reason = engine.answer(
                        "Give one complete sentence explaining why the supplied weather suits this activity. Use the request's language. " +
                            "Describe the conditions qualitatively. The app supplies exact dates and numbers.",
                        "$heading\n$columns\n${table(listOf(id))}", 64
                    )
                    require(isCompletePlannerExplanation(reason, activity)) { "Incomplete planner explanation" }
                    render(ExplainedHour(id, reason))
                }.joinToString("\n\n")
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
    answer: suspend (String, String, Int, ResponseFormat?) -> String
): String {
    val contract = HomeAdviceContract(options.language)
    var usedGrammarRetry = false
    val raw = generateHomeJson(ResponseFormat.json(contract.schema())) { format ->
        if (format == null) {
            usedGrammarRetry = true
            onRetry("home format=plain-json reason=constraint_parser")
            options.replayOutput?.invoke("Retrying after a native grammar error.")
        }
        answer(options.systemInstructions, options.prompt, options.maxOutputTokens, format)
    }
    options.replayOutput?.invoke(if (usedGrammarRetry) "Plain JSON reply:\n$raw" else "First reply:\n$raw")
    val first = try {
        contract.review(raw)
    } catch (e: InvalidHomeAdvice) {
        if (usedGrammarRetry) throw e
        HomeAdviceReview(emptyMap(), HomeTip.entries.associateWith { "invalid_json" })
    }
    if (first.issues.isEmpty()) return raw
    if (usedGrammarRetry) return Json.encodeToString(first.requireComplete())

    currentCoroutineContext().ensureActive()
    val report = "home format=repair fields=${first.describeIssues()}"
    onRetry(report)
    options.replayOutput?.invoke(report)
    val prompt = buildString {
        append(options.prompt)
        if (first.accepted.isNotEmpty()) {
            append("\nThese roles are already filled. Return only the missing roles.\n")
            append(first.accepted.keys.joinToString { it.key })
        }
    }
    val limit = minOf(options.maxOutputTokens, 24 + 60 * first.issues.size)
    val repair = try {
        answer(contract.repairInstructions(first), prompt, limit, ResponseFormat.json(contract.repairSchema(first)))
    } catch (e: Exception) {
        if (e is CancellationException || !e.isHomeGrammarFailure()) throw e
        throw InvalidHomeAdvice(AdviceProblem.INCOMPLETE, "repair_parser ${first.describeIssues()}", first.suggestions())
    }
    options.replayOutput?.invoke("Repair reply:\n$repair")
    return Json.encodeToString(contract.mergeRepair(first, repair).requireComplete())
}

/** A failed structured conversation is closed by answer() before starting a fresh one on the same engine. */
internal suspend fun generateHomeJson(
    shape: ResponseFormat,
    answer: suspend (ResponseFormat?) -> String
): String {
    try {
        return answer(shape)
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        if (!e.isHomeGrammarFailure()) throw e
    }
    currentCoroutineContext().ensureActive()
    return answer(null)
}

private fun Exception.isHomeGrammarFailure() = generateSequence<Throwable>(this) { it.cause }.any {
    val message = it.message.orEmpty()
    message.contains("Failed to commit token: Parser Error") || message.contains("Stop: ParserTooComplex")
}
