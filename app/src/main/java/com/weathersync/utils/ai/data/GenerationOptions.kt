package com.weathersync.utils.ai.data

import com.weathersync.features.home.domain.AdviceWeather

/**
 * @param useStructuredOutput set this to true when generating suggestions for the home page
 */
data class GenerationOptions(
    val systemInstructions: String,
    val prompt: String,
    val useStructuredOutput: Boolean,
    val maxOutputTokens: Int,
    val temperature: Double = 1.0,
    val topP: Double = 1.0,
    val topK: Int = 10,
    val language: String = java.util.Locale.getDefault().language,
    // Supplied only by the opt-in instrumentation replay with fixed, public weather inputs.
    val replayOutput: ((String) -> Unit)? = null,
    val homeWeather: AdviceWeather? = null
)
