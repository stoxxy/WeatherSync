package com.weathersync.features.home.domain

import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.data.hasAdvice
import com.weathersync.features.home.data.db.HomeCache
import com.weathersync.utils.ai.AIClientProvider
import com.weathersync.utils.ai.data.GenerationOptions
import com.weathersync.utils.subscription.IsSubscribed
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
        if (saved?.first == currentWeather) saved.second?.takeIf { it.hasAdvice() }?.let { return it }
        if (isLimitReached) return Suggestions()
        return generateFreshSuggestions(isSubscribed, currentWeather)
    }

    internal suspend fun generateFreshSuggestions(
        isSubscribed: IsSubscribed,
        currentWeather: CurrentWeather,
        language: String = Locale.getDefault().language
    ): Suggestions {
        val contract = HomeAdviceContract(language)
        val plainText = aiClientProvider.getAIClient(isSubscribed).generate(
            generationOptions = GenerationOptions(
                systemInstructions = contract.instructions,
                prompt = homeWeatherFacts(currentWeather),
                language = language,
                useStructuredOutput = true,
                maxOutputTokens = 384,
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
        contract.validate(suggestions)
        return suggestions
    }
    suspend fun cachedSnapshot() = currentWeatherDAO.readSnapshot()
    suspend fun saveSnapshot(weather: CurrentWeather, suggestions: Suggestions) =
        currentWeatherDAO.saveSnapshot(weather, suggestions)
}
