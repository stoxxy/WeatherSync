package com.weathersync.utils.ai

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.weathersync.di.activityPlanningModule
import com.weathersync.di.homeModule
import com.weathersync.di.utilsModule
import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.features.activityPlanning.domain.ActivityPlanningAIRepository
import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.db.HomeCache
import com.weathersync.features.home.domain.HomeAdviceContract
import com.weathersync.features.home.domain.HomeAIRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import com.google.ai.edge.litertlm.ResponseFormat
import kotlinx.serialization.json.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.assertFailsWith
import org.junit.Assert.assertSame
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class LocalAIWiringTest {
    @Test fun homeSchemaRequiresAnActionAndWeatherReasonForEveryRole() {
        val homeAdviceFormat = ResponseFormat.json(HomeAdviceContract("en").schema())
        assertEquals(ResponseFormat.Type.JSON_OBJECT, homeAdviceFormat.type)
        val schema = Json.parseToJsonElement(homeAdviceFormat.schemaOrPattern).jsonObject
        val names = setOf("outing", "everyday", "caution1", "caution2", "wear", "bring")
        assertEquals(names, schema.getValue("required").jsonArray.map { it.jsonPrimitive.content }.toSet())
        assertEquals(names, schema.getValue("properties").jsonObject.keys)
        assertEquals(JsonPrimitive(false), schema["additionalProperties"])
        for (field in schema.getValue("properties").jsonObject.values) {
            assertEquals(JsonPrimitive("object"), field.jsonObject["type"])
            assertEquals(setOf("action", "reason"), field.jsonObject.getValue("required").jsonArray
                .map { it.jsonPrimitive.content }.toSet())
            assertEquals(JsonPrimitive(false), field.jsonObject["additionalProperties"])
            for (part in field.jsonObject.getValue("properties").jsonObject.values) {
                assertEquals(mapOf("type" to JsonPrimitive("string")), part.jsonObject.toMap())
            }
        }
    }

    @Test fun homeRetriesOnlyTheRecordedGrammarErrorInAnUnconstrainedConversation() = runTest {
        val shape = ResponseFormat.json(HomeAdviceContract("en").schema())
        val attempts = mutableListOf<ResponseFormat?>()
        val raw = generateHomeJson(shape) { format ->
            attempts.add(format)
            if (format != null) throw IllegalStateException(
                "INTERNAL: Failed to commit token: Parser Error: token 'id' doesn't satisfy the grammar"
            )
            "full second response"
        }
        assertEquals(listOf(shape, null), attempts)
        assertEquals("full second response", raw)
    }

    @Test fun homeDoesNotRetrySuccessCancellationOrEngineFailureAndStopsAfterOneFallback() = runTest {
        val shape = ResponseFormat.json(HomeAdviceContract("en").schema())
        val attempts = mutableListOf<ResponseFormat?>()
        assertEquals("complete", generateHomeJson(shape) { format ->
            attempts.add(format)
            "complete"
        })
        assertEquals(listOf(shape), attempts)

        for (error in listOf(IllegalStateException("engine unavailable"),
            CancellationException("Stop: ParserTooComplex"))) {
            attempts.clear()
            val thrown = assertFailsWith<Exception> {
                generateHomeJson(shape) { format ->
                    attempts.add(format)
                    throw error
                }
            }
            assertSame(error, thrown)
            assertEquals(listOf(shape), attempts)
        }

        attempts.clear()
        assertFailsWith<IllegalStateException> {
            generateHomeJson(shape) { format ->
                attempts.add(format)
                throw IllegalStateException("Stop: ParserTooComplex")
            }
        }
        assertEquals(listOf(shape, null), attempts)
    }

    @Test fun freeAndPremiumRoutesUseOneLocalClient() = runTest {
        val model = mockk<LocalWeatherAI>()
        val weather = CurrentWeather(locality = "Wrocław", tempUnit = "°C", windSpeedUnit = "km/h",
            temp = 2.0, windSpeed = 4.0, weatherCode = 3)
        val forecast = Forecast(emptyList(), 2, weather.locality)
        val cache = mockk<HomeCache>()
        coEvery { cache.readSnapshot() } returns null
        coEvery { model.generate(any()) } returns """{"recommendedActivities":["Walk in a sheltered park.","Run errands on foot."],"unrecommendedActivities":["Avoid exposed bridges.","Avoid long stops outdoors."],"whatToBring":["Wear a windbreaker.","Bring a warm layer."]}"""
        coEvery { model.plan("walking", forecast, any()) } returns "Local plan"
        val app = koinApplication {
            androidContext(ApplicationProvider.getApplicationContext())
            modules(homeModule, activityPlanningModule, utilsModule, module {
                single<LocalWeatherAI> { model }
                factory<HomeCache> { cache }
            })
        }
        try {
            val home = app.koin.get<HomeAIRepository>()
            val planner = app.koin.get<ActivityPlanningAIRepository>()
            for (subscribed in listOf(false, true)) {
                assertEquals(listOf("Walk in a sheltered park.", "Run errands on foot."), home.generateSuggestions(false, subscribed, weather).recommendedActivities)
                assertEquals("Local plan", planner.generateRecommendations("walking", subscribed, forecast))
            }
            home.generateSuggestions(true, false, weather)
            coVerify(exactly = 2) { model.generate(any()) }
            coVerify(exactly = 2) { model.plan("walking", forecast, any()) }
        } finally {
            app.close()
        }
    }
}
