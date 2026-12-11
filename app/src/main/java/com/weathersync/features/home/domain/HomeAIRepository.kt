package com.weathersync.features.home.domain

import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.data.hasAdvice
import com.weathersync.features.home.data.db.HomeCache
import com.weathersync.utils.ai.AIClientProvider
import com.weathersync.utils.ai.data.GenerationOptions
import com.weathersync.utils.subscription.IsSubscribed
import java.util.Locale

data class HomeAdviceResult(val suggestions: Suggestions, val generated: Boolean)

class HomeAIRepository(
    private val aiClientProvider: AIClientProvider,
    private val currentWeatherDAO: HomeCache
) {
    suspend fun generateSuggestions(
        isLimitReached: Boolean,
        isSubscribed: IsSubscribed,
        currentWeather: CurrentWeather,
        refresh: Boolean = false): HomeAdviceResult {
        val saved = if (refresh) null else currentWeatherDAO.readSnapshot()
        if (saved?.weather == currentWeather) saved.suggestions?.takeIf { it.hasAdvice() }?.let {
            return HomeAdviceResult(it, generated = false)
        }
        if (isLimitReached) return HomeAdviceResult(Suggestions(), generated = false)
        return HomeAdviceResult(generateFreshSuggestions(isSubscribed, currentWeather), generated = true)
    }

    internal suspend fun generateFreshSuggestions(
        isSubscribed: IsSubscribed,
        currentWeather: CurrentWeather,
        language: String = Locale.getDefault().language,
        replayOutput: ((String) -> Unit)? = null
    ): Suggestions {
        val contract = HomeAdviceContract(language)
        val plainText = aiClientProvider.getAIClient(isSubscribed).generate(
            generationOptions = GenerationOptions(
                systemInstructions = contract.instructions,
                prompt = homeWeatherFacts(currentWeather),
                homeWeather = AdviceWeather.from(currentWeather),
                language = language,
                replayOutput = replayOutput,
                useStructuredOutput = true,
                maxOutputTokens = 384,
                topP = 0.8,
                topK = 10
            )
        )
        return contract.validate(contract.decode(plainText))
    }
    suspend fun cachedSnapshot() = currentWeatherDAO.readSnapshot()
    suspend fun saveSnapshot(weather: CurrentWeather, suggestions: Suggestions) =
        currentWeatherDAO.saveSnapshot(weather, suggestions)
}
