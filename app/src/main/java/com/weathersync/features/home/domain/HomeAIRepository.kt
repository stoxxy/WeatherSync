package com.weathersync.features.home.domain

import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.data.db.HomeCache
import com.weathersync.utils.ai.AIClientProvider
import com.weathersync.utils.ai.data.GenerationOptions
import com.weathersync.utils.subscription.IsSubscribed
import com.weathersync.utils.weather.weatherCodeToDescription
import kotlinx.serialization.json.Json
import java.util.Locale

class HomeAIRepository(
    private val aiClientProvider: AIClientProvider,
    private val currentWeatherDAO: HomeCache
) {
    suspend fun generateSuggestions(
        isLimitReached: Boolean,
        isSubscribed: IsSubscribed,
        currentWeather: CurrentWeather): Suggestions {
        if (isLimitReached) {
            val saved = currentWeatherDAO.readSnapshot()
            return saved?.second?.takeIf { saved.first == currentWeather } ?: Suggestions()
        }
        val prompt = constructSuggestionsPrompt(currentWeather)
        val plainText = aiClientProvider.getAIClient(isSubscribed).generate(
            generationOptions = GenerationOptions(
                systemInstructions = systemInstructions,
                prompt = prompt,
                useStructuredOutput = true,
                maxOutputTokens = 2000,
                topP = 0.8,
                topK = 10
            )
        )
        val json = plainText.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val suggestions = Json.decodeFromString<Suggestions>(json)
        require(listOf(suggestions.recommendedActivities, suggestions.unrecommendedActivities, suggestions.whatToBring)
            .all { items -> items.isNotEmpty() && items.all(String::isNotBlank) }) { "Incomplete local suggestions" }
        val recommended = suggestions.recommendedActivities.map { it.trim().lowercase(Locale.ROOT) }
        val avoided = suggestions.unrecommendedActivities.map { it.trim().lowercase(Locale.ROOT) }
        require(recommended.distinct().size == recommended.size && avoided.distinct().size == avoided.size &&
            recommended.intersect(avoided.toSet()).isEmpty()) { "Duplicate or conflicting suggestions" }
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

    private val systemInstructions =
        """Generate short not repeating suggestions based on weather data.
             Make sure to give a reason behind every suggestion.
            Give suggestions that don't contradict themselves (contradiction can happen when an activity is marked as recommended and unrecommended at the same time).  
            Don't make very obvious recommendations.
            Don't recommend 18+ activities (such as going to the bar).
            Use language: ${Locale.getDefault().language}.
            In the unrecommended activities use pronouns like don't or avoid, in recommended activities and what to wear/bring suggestions use encouraging pronouns.
            Every recommendation MUST be printed without numeration, *, #, dots at the end, with uppercase first letter.
        """.trimIndent()
}
