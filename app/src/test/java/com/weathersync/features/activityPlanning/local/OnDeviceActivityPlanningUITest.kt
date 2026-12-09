package com.weathersync.features.activityPlanning.local

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.weathersync.R
import com.weathersync.common.ui.getString
import com.weathersync.features.activityPlanning.data.ForecastUnits
import com.weathersync.features.activityPlanning.data.Hourly
import com.weathersync.features.activityPlanning.data.OpenMeteoForecast
import com.weathersync.features.activityPlanning.presentation.ui.OnDeviceActivityPlanningScreenContent
import com.weathersync.ui.theme.WeatherSyncTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

@org.junit.runner.RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
class OnDeviceActivityPlanningUITest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun originalPlannerInputDispatchesLocalGeneration() {
        val generationCount = AtomicInteger(0)
        val initialState = LocalPlannerUiState(
            hasModel = true,
            forecast = SavedForecast(
                data = forecast(),
                locality = "Wrocław",
                zone = "Europe/Warsaw",
                fetchedAt = Instant.parse("2026-12-07T18:00:00Z"),
                days = 2
            )
        )

        composeRule.setContent {
            var state by remember { mutableStateOf(initialState) }
            WeatherSyncTheme(darkTheme = true) {
                Surface {
                    OnDeviceActivityPlanningScreenContent(
                        state = state,
                        permissionDenied = false,
                        onImportModel = {},
                        onRefreshForecast = {},
                        onOpenSettings = {},
                        onProfileChanged = { state = state.copy(profile = it) },
                        onDroneWindChanged = { state = state.copy(droneMaxWindKmh = it) },
                        onActivityChanged = { state = state.copy(activity = it) },
                        onGenerate = { generationCount.incrementAndGet() }
                    )
                }
            }
        }

        composeRule.onNodeWithText(getString(R.string.local_on_device_ai)).assertIsDisplayed()
        composeRule.onNodeWithText(getString(R.string.local_replace_model)).assertIsDisplayed()
        composeRule.onNodeWithTag("ActivityTextField")
            .performScrollTo()
            .performTextReplacement("walking")
        composeRule.onNodeWithText(getString(R.string.find_optimal_times))
            .performScrollTo()
            .performClick()

        composeRule.runOnIdle { assertEquals(1, generationCount.get()) }
    }

    private fun forecast() = OpenMeteoForecast(
        forecastUnits = ForecastUnits(
            time = "iso8601",
            temp = "°C",
            humidity = "%",
            apparentTemp = "°C",
            windSpeed = "km/h",
            precipProb = "%",
            weatherCode = "wmo code",
            visibility = "km",
            pressure = "hPa"
        ),
        hourly = Hourly(
            time = listOf("2026-12-08T10:00"),
            temp = listOf(3.0),
            humidity = listOf(70.0),
            apparentTemp = listOf(1.0),
            windSpeed = listOf(8.0),
            precipProb = listOf(10.0),
            weatherCode = listOf(2),
            visibility = listOf(10.0),
            pressure = listOf(1000.0)
        ),
        locality = "Wrocław"
    )
}
