package com.weathersync.utils.ai

import com.weathersync.utils.ai.gemini.GeminiClient
import com.weathersync.utils.ai.openai.OpenAIClient
import com.weathersync.utils.subscription.IsSubscribed
import io.ktor.client.engine.cio.CIO

class AIClientProvider private constructor(private val select: (IsSubscribed) -> AIClient) {
    constructor(local: AIClient) : this({ local })
    constructor(openAIClient: OpenAIClient, geminiClient: GeminiClient) :
        this({ subscribed -> if (subscribed) openAIClient else geminiClient })

    fun getAIClient(isSubscribed: IsSubscribed): AIClient = select(isSubscribed)
}
