package com.weathersync.utils.ai

import com.weathersync.features.activityPlanning.domain.PlanAnswer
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
import com.weathersync.features.home.domain.HomeAIRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class LocalAIWiringTest {
    @Test fun freeAndPremiumRoutesUseOneLocalClient() = runTest {
        val model = mockk<LocalWeatherAI>()
        val weather = CurrentWeather(locality = "Wrocław", tempUnit = "°C", windSpeedUnit = "km/h",
            temp = 2.0, windSpeed = 4.0, weatherCode = 3)
        val forecast = Forecast(emptyList(), 2, weather.locality)
        val cache = mockk<HomeCache>()
        coEvery { cache.readSnapshot() } returns null
        coEvery { model.generate(any()) } returns """{"recommendedActivities":["Walk in a sheltered park.","Run errands on foot."],"unrecommendedActivities":["Avoid exposed bridges.","Avoid long stops outdoors."],"whatToBring":["Wear a windbreaker.","Bring a warm layer."]}"""
        coEvery { model.plan("walking", forecast, any()) } returns PlanAnswer("Local plan", java.time.LocalDateTime.MAX)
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
                val advice = home.generateSuggestions(false, subscribed, weather)
                assertEquals(listOf("Walk in a sheltered park.", "Run errands on foot."), advice.suggestions.recommendedActivities)
                assertTrue(advice.generated)
                assertEquals("Local plan", planner.generateRecommendations("walking", subscribed, forecast).text)
            }
            assertFalse(home.generateSuggestions(true, false, weather).generated)
            coVerify(exactly = 2) { model.generate(any()) }
            coVerify(exactly = 2) { model.plan("walking", forecast, any()) }
        } finally {
            app.close()
        }
    }
}
