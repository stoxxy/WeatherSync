package com.weathersync.features.home.domain

import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.data.db.HomeCache
import com.weathersync.utils.ai.AIClientProvider
import com.weathersync.utils.ai.data.GenerationOptions
import com.weathersync.utils.subscription.IsSubscribed
import com.weathersync.utils.weather.weatherCodeToDescription
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.util.Locale

internal enum class AdviceProblem { JSON, INCOMPLETE, CONFLICT }

internal class InvalidHomeAdvice(val problem: AdviceProblem) : IllegalArgumentException(problem.name)

class HomeAIRepository(
    private val aiClientProvider: AIClientProvider,
    private val currentWeatherDAO: HomeCache
) {
    suspend fun generateSuggestions(
        isLimitReached: Boolean,
        isSubscribed: IsSubscribed,
        currentWeather: CurrentWeather): Suggestions {
        val saved = currentWeatherDAO.readSnapshot()
        if (saved?.first == currentWeather) saved.second?.let { return it }
        if (isLimitReached) return Suggestions()
        val prompt = constructSuggestionsPrompt(currentWeather)
        val plainText = aiClientProvider.getAIClient(isSubscribed).generate(
            generationOptions = GenerationOptions(
                systemInstructions = systemInstructions,
                prompt = prompt,
                useStructuredOutput = true,
                maxOutputTokens = 192,
                topP = 0.8,
                topK = 10
            )
        )
        val json = plainText.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val suggestions = try {
            Json.decodeFromString<Suggestions>(json)
        } catch (_: SerializationException) {
            throw InvalidHomeAdvice(AdviceProblem.JSON)
        }
        val groups = listOf(suggestions.recommendedActivities, suggestions.unrecommendedActivities, suggestions.whatToBring)
        if (groups.any { items -> items.isEmpty() || items.any(String::isBlank) }) {
            throw InvalidHomeAdvice(AdviceProblem.INCOMPLETE)
        }
        val recommended = suggestions.recommendedActivities.map { it.trim().lowercase(Locale.ROOT) }
        val avoided = suggestions.unrecommendedActivities.map { it.trim().lowercase(Locale.ROOT) }
        if (recommended.distinct().size != recommended.size || avoided.distinct().size != avoided.size ||
            recommended.intersect(avoided.toSet()).isNotEmpty()) {
            throw InvalidHomeAdvice(AdviceProblem.CONFLICT)
        }
        return suggestions
    }
    suspend fun cachedSnapshot() = currentWeatherDAO.readSnapshot()
    suspend fun saveSnapshot(weather: CurrentWeather, suggestions: Suggestions) =
        currentWeatherDAO.saveSnapshot(weather, suggestions)

    private fun constructSuggestionsPrompt(currentWeather: CurrentWeather) =
        """Temperature: ${currentWeather.temp} ${currentWeather.tempUnit},
            Wind speed: ${currentWeather.windSpeed} ${currentWeather.windSpeedUnit},
            Current local time: ${currentWeather.time}, locality: ${currentWeather.locality},
            Weather description: ${weatherCodeToDescription(currentWeather.weatherCode)}.
        """.trimMargin()

    private val systemInstructions: String
        get() = "In ${Locale.getDefault().language}, give one suitable activity, one different activity to avoid, " +
            "and one item to wear or bring. Give a brief weather-related reason in each item. " +
            "Use short sentences and family-friendly activities."
}
