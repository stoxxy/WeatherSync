package com.weathersync.features.activityPlanning.presentation.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.weathersync.features.activityPlanning.data.ForecastUnits
import com.weathersync.features.activityPlanning.data.Hourly
import com.weathersync.features.activityPlanning.data.OpenMeteoForecast
import com.weathersync.features.activityPlanning.domain.PlanProgress
import com.weathersync.features.activityPlanning.local.SavedForecast
import com.weathersync.features.activityPlanning.presentation.ActivityPlanningUIState
import com.weathersync.features.activityPlanning.presentation.PlannerOperation
import com.weathersync.ui.theme.WeatherSyncTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ActivityPlanningScreenTest {
    @get:Rule val compose = createComposeRule()
    private val state = mutableStateOf(ActivityPlanningUIState())
    private var imports = 0
    private var requestedDays = 0
    private var generated = 0
    private var cancelled = false

    private fun render(initial: ActivityPlanningUIState) {
        state.value = initial
        compose.setContent {
            WeatherSyncTheme {
                Surface {
                    ActivityPlanningScreenContent(
                        state = state.value, denied = false,
                        onImport = { imports++ },
                        onRefresh = { requestedDays = it },
                        onInput = { state.value = state.value.copy(activity = it) },
                        onLimits = { state.value = state.value.copy(constraints = it) },
                        onGenerate = { generated++ },
                        onCancel = { cancelled = true }
                    )
                }
            }
        }
    }

    @Test fun firstLaunchOnlyImportsOrFetchesOnExplicitRequest() {
        render(ActivityPlanningUIState())
        compose.onNodeWithTag("GeneratePlan").assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(0, requestedDays)
            assertEquals(0, imports)
        }
        compose.onNodeWithTag("ImportModel").performScrollTo().performClick()
        compose.onNodeWithTag("Refresh2").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(2, requestedDays)
            assertEquals(1, imports)
        }
        compose.onNodeWithTag("Refresh7").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(7, requestedDays) }
    }

    @Test fun invalidWindDisablesPlanningUntilCorrected() {
        render(ActivityPlanningUIState(hasModel = true, forecast = saved()))
        compose.onNodeWithTag("GeneratePlan").assertIsNotEnabled()
        compose.onNodeWithTag("ActivityTextField").performScrollTo().performTextReplacement("Spacer")
        compose.onNodeWithTag("PlannerLimits").performScrollTo().performClick()
        compose.onNodeWithTag("PlannerWind").performScrollTo().performTextReplacement("0")
        compose.onNodeWithTag("GeneratePlan").assertIsNotEnabled()
        compose.onNodeWithTag("PlannerWind").performScrollTo().performTextReplacement("8,5")
        compose.onNodeWithTag("GeneratePlan").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals("8,5", state.value.constraints.wind)
            assertEquals(1, generated)
        }
    }

    @Test fun generationShowsProgressAndCanBeCancelled() {
        render(ActivityPlanningUIState(operation = PlannerOperation.GENERATE, progress = PlanProgress(1, 4)))
        compose.onNodeWithTag("ActivityPlannerProgress").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("CancelPlan").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(cancelled) }
    }

    @Test fun resultDisplaysTheLocalWeekdayOfTheSelectedStart() {
        val start = java.time.LocalDateTime.of(2026, 12, 16, 17, 0)
        val weekday = start.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL,
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                .targetContext.resources.configuration.locales[0])
        render(ActivityPlanningUIState(firstStart = start, result = "2026-12-16 17:00 · 3.0 °C · 8.0 km/h · 5.0%\nLight wind."))
        compose.onNodeWithText(weekday, substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun resultPreservesMeasurementsAndModelExplanation() {
        render(ActivityPlanningUIState(
            result = "2026-12-14 08:00 · 3.0 °C · 8.0 km/h · 5.0%\nSłaby wiatr sprzyja spacerowi."
        ))
        compose.onNodeWithText("3.0 °C · 8.0 km/h · 5.0%").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Słaby wiatr sprzyja spacerowi.").performScrollTo().assertIsDisplayed()
    }

    private fun saved() = SavedForecast(
        data = OpenMeteoForecast(
            forecastUnits = ForecastUnits("iso8601", "°C", "%", "°C", "km/h", "%", "wmo code", "m", "hPa"),
            hourly = Hourly(listOf("2026-12-14T07:00"), listOf(3.0), listOf(70.0), listOf(1.0), listOf(8.0),
                listOf(5.0), listOf(2), listOf(10000.0), listOf(1000.0)),
            displayZone = "Europe/Warsaw"
        ),
        locality = "Wrocław", zone = "Europe/Warsaw", fetchedAt = Instant.parse("2026-12-13T21:00:00Z"), days = 2
    )
}
