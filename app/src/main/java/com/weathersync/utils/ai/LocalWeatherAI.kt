package com.weathersync.utils.ai

import com.weathersync.features.activityPlanning.domain.PlanAnswer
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
import com.weathersync.features.activityPlanning.domain.PlanConstraints
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.LocalDateTime

@OptIn(ExperimentalApi::class)
internal class LocalWeatherAI(
    private val store: LocalPlannerStore,
    private val nowAtRequest: () -> LocalDateTime = LocalDateTime::now,
    // The application uses adaptive batches. Tests can opt into the historical
    // fixed-size variant only to reproduce benchmark results.
    private val multipass: Boolean = false
) {
    suspend fun plan(
        activity: String,
        forecast: Forecast,
        use24h: Boolean,
        constraints: PlanConstraints = PlanConstraints(),
        replayOutput: ((String) -> Unit)? = null
    ): PlanAnswer {
        val planner = ForecastPlanner(activity, forecast, nowAtRequest(), constraints)
        return store.withTextEngine { engine ->
            val resolved = planner.forRequest { calendar ->
                val key = engine.readCalendar(calendar)
                replayOutput?.invoke("Planner calendar: $key")
                key
            }
            resolved.generate(resolved.batches(multipass), use24h, nowAtRequest) { query ->
                currentCoroutineContext().ensureActive()
                val raw = if (query.final) {
                    val json = engine.answer(query.instructions, query.prompt, query.outputTokens,
                        ResponseFormat.json(query.schema()), allowEmpty = true)
                    replayOutput?.invoke("Planner raw JSON:\n$json")
                    query.parse(json)
                } else {
                    val selection = engine.answer(query.instructions, query.prompt, query.outputTokens,
                        ResponseFormat.regex(query.pattern), allowEmpty = true)
                    replayOutput?.invoke("Planner group selection: $selection")
                    selection
                }
                replayOutput?.invoke("Planner starts=${query.starts.size} final=${query.final} reply:\n$raw")
                raw
            }
        }
    }

    internal suspend fun Engine.readCalendar(calendar: CalendarQuery): String {
        val raw = answer(calendar.instructions, calendar.prompt, calendar.outputTokens,
            ResponseFormat.regex(calendar.pattern), allowEmpty = true)
        return calendar.decode(raw)
    }

    internal suspend fun Engine.answer(
        system: String, prompt: String, limit: Int, format: ResponseFormat? = null, allowEmpty: Boolean = false,
        benchmark: ((Double, Int, Int) -> Unit)? = null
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
                benchmark?.invoke(metrics.timeToFirstTokenInSecond.toDouble(),
                    metrics.lastPrefillTokenCount.toInt(), metrics.lastDecodeTokenCount.toInt())
                android.util.Log.i("WeatherSyncAI", "firstTokenSec=${metrics.timeToFirstTokenInSecond} " +
                    "inputTokens=${metrics.lastPrefillTokenCount} outputTokens=${metrics.lastDecodeTokenCount}")
            }
            message.trim().also { require(allowEmpty || it.isNotBlank()) { "The local model returned empty text" } }
        }
    }
}
