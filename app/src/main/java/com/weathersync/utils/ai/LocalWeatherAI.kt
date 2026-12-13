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
import com.weathersync.utils.ai.data.GenerationOptions
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.LocalDateTime

internal fun localErrorResource(error: Exception, fallback: Int): Int = when (error) {
    is InvalidPlannerActivity -> com.weathersync.R.string.local_invalid_request
    is ConfirmPlanDuration -> com.weathersync.R.string.planner_confirm_duration
    is NoForecastWindow -> com.weathersync.R.string.planner_no_window
    is NoModelSuggestion -> com.weathersync.R.string.planner_no_suggestion
    is ForecastTooDetailed -> com.weathersync.R.string.planner_too_large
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
            // Do not pass free-text patterns to the native constraint compiler.
            // A native abort cannot be recovered by catching a Kotlin exception.
            generateLocalHomeAdvice(generationOptions) { instructions, prompt, limit, _ ->
                engine.answer(instructions, prompt, limit, allowEmpty = true)
            }
        }
    }

    suspend fun plan(
        activity: String,
        forecast: Forecast,
        use24h: Boolean,
        constraints: PlanConstraints = PlanConstraints(),
        replayOutput: ((String) -> Unit)? = null
    ): PlanAnswer = priority.plan {
        val planner = ForecastPlanner(activity, forecast, nowAtRequest(), constraints)
        val batches = planner.batches(multipass)
        store.withTextEngine { engine ->
            planner.generate(batches, use24h, nowAtRequest) { query ->
                currentCoroutineContext().ensureActive()
                val raw = engine.answer(query.instructions, query.prompt, query.outputTokens,
                    if (query.final) null else ResponseFormat.regex(query.pattern), allowEmpty = true)
                replayOutput?.invoke("Planner starts=${query.starts.size} final=${query.final} reply:\n$raw")
                raw
            }
        }
    }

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
