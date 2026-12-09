package com.weathersync.utils.ai

import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.features.activityPlanning.local.LocalPlannerStore
import com.weathersync.utils.ai.data.GenerationOptions
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

internal fun localErrorResource(error: Exception, fallback: Int): Int = when (error) {
    is com.weathersync.features.activityPlanning.local.MissingLocalModel -> com.weathersync.R.string.local_model_setup
    is com.weathersync.features.activityPlanning.local.InsufficientMemoryException -> com.weathersync.R.string.local_memory_error
    else -> fallback
}

@OptIn(ExperimentalApi::class)
internal class LocalWeatherAI(private val store: LocalPlannerStore) : AIClient {
    override suspend fun generate(generationOptions: GenerationOptions): String = store.withTextEngine { engine ->
        engine.answer(
            generationOptions.systemInstructions + "\nReturn only JSON with three string arrays: " +
                "recommendedActivities, unrecommendedActivities, whatToBring. Give 1-2 short items in each.",
            generationOptions.prompt, 256
        )
    }

    suspend fun plan(activity: String, forecast: Forecast, use24h: Boolean): String {
        require(activity.isNotBlank() && forecast.forecast.isNotEmpty())
        val rows = forecast.forecast
        val now = LocalDateTime.now()
        val formatter = DateTimeFormatter.ofPattern(if (use24h) "yyyy-MM-dd HH:mm" else "yyyy-MM-dd hh:mm a")
        val displayFormat = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).withLocale(Locale.getDefault())
        val times = rows.map { LocalDateTime.parse(it.time.value.toString(), displayFormat) }
        val candidates = rows.indices.filter { times[it] >= now.withMinute(0).withSecond(0).withNano(0) }
        require(candidates.isNotEmpty()) { "Forecast has expired" }
        val heading = "Local time: ${now.withSecond(0).withNano(0)}. Place: ${forecast.locality}. Request: $activity"
        val unit = rows.first()
        val columns = "id,date/hour,temp(${unit.temp.unit}),wind(${unit.windSpeed.unit}),rain%,humidity%,WMO,visibility(${unit.visibility.unit})"
        fun table(ids: List<Int>) = ids.joinToString("\n") { i ->
            val w = rows[i]
            "$i,${times[i]},${w.temp.value},${w.windSpeed.value},${w.precipProb.value},${w.humidity.value},${w.weatherCode.value},${w.visibility.value}"
        }
        return store.withTextEngine { engine ->
            suspend fun shortlist(ids: List<Int>): List<Int> {
                val alternatives = ids.joinToString("|")
                val pattern = "NONE|($alternatives)(,($alternatives)){0,2}"
                val answer = engine.answer(
                    "Select up to three distinct best hours for the request. Respect exact date, time and place. " +
                        "Return NONE for no suitable hour or invalid request. Return only IDs separated by commas.",
                    "$heading\n$columns\n${table(ids)}", 24, pattern
                )
                return parseForecastSelection(answer, ids)
            }
            val chosen = rankForecastHours(candidates, ::shortlist)
            if (chosen.isEmpty()) {
                engine.answer("Explain briefly in the language of the request that there is no suitable forecast hour. Do not invent conditions.", heading, 64)
            } else {
                chosen.map { id ->
                    val reason = engine.answer(
                        "Give one brief reason for doing this activity in the supplied conditions. Use the request's language. " +
                            "Describe the conditions qualitatively. The app supplies exact dates and numbers.",
                        "$heading\n$columns\n${table(listOf(id))}", 64
                    )
                    val w = rows[id]
                    "${times[id].format(formatter)} · ${w.temp.value} ${w.temp.unit} · ${w.windSpeed.value} ${w.windSpeed.unit} · ${w.precipProb.value}%\n$reason"
                }.joinToString("\n\n")
            }
        }
    }

    private suspend fun Engine.answer(system: String, prompt: String, limit: Int, pattern: String? = null): String {
        currentCoroutineContext().ensureActive()
        val config = ConversationConfig(
            systemInstruction = Contents.of(system),
            samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
            maxOutputToken = limit,
            thinkingConfig = ThinkingConfig(enableThinking = false),
            enableResponseFormat = pattern != null
        )
        return createConversation(config).use { conversation ->
            val message = if (pattern == null) conversation.sendMessage(prompt)
                else conversation.sendMessage(prompt, responseFormat = ResponseFormat.regex(pattern))
            if (com.weathersync.BuildConfig.DEBUG) {
                val metrics = conversation.getBenchmarkInfo()
                android.util.Log.i("WeatherSyncAI", "firstTokenSec=${metrics.timeToFirstTokenInSecond} " +
                    "inputTokens=${metrics.lastPrefillTokenCount} outputTokens=${metrics.lastDecodeTokenCount}")
            }
            message.toString().trim().also { require(it.isNotBlank()) { "The local model returned empty text" } }
        }
    }
}
