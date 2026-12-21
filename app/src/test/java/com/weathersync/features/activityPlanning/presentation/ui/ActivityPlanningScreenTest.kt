package com.weathersync.features.activityPlanning.presentation.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.material3.Surface
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalView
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
import com.weathersync.R
import com.weathersync.features.activityPlanning.data.ForecastUnits
import com.weathersync.features.activityPlanning.data.Hourly
import com.weathersync.features.activityPlanning.data.OpenMeteoForecast
import com.weathersync.features.activityPlanning.domain.PlanProgress
import com.weathersync.features.activityPlanning.local.SavedForecast
import com.weathersync.features.activityPlanning.presentation.ActivityPlanningUIState
import com.weathersync.features.activityPlanning.presentation.PlannerError
import com.weathersync.features.activityPlanning.presentation.PlannerOperation
import com.weathersync.ui.theme.WeatherSyncTheme
import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
class ActivityPlanningScreenTest {
    @get:Rule val compose = createComposeRule()
    private val state = mutableStateOf(ActivityPlanningUIState())
    private var imports = 0
    private var requestedDays = 0
    private var generated = 0
    private var cancelled = false
    private var renderedView: View? = null

    private fun render(initial: ActivityPlanningUIState, darkTheme: Boolean = true) {
        state.value = initial
        compose.setContent {
            val view = LocalView.current
            SideEffect { renderedView = view }
            WeatherSyncTheme(darkTheme = darkTheme) {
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

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "en-rUS-w412dp-h892dp-xxhdpi")
    @Test fun freshnessWarningsAreCapturedForDocumentation() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val initial = ActivityPlanningUIState(
            activity = "Walk",
            hasModel = true,
            forecast = saved(),
            stale = true
        )
        render(initial, darkTheme = false)

        compose.onNodeWithText(context.getString(R.string.ap_stale)).assertIsDisplayed()
        compose.onNodeWithTag("GeneratePlan").assertIsEnabled().assertIsDisplayed()
        saveRootScreenshot("freshness-stale-after-6h.png")

        compose.runOnIdle { state.value = initial.copy(stale = false, expired = true) }
        compose.waitForIdle()
        compose.onNodeWithText(context.getString(R.string.ap_expired)).assertIsDisplayed()
        compose.onNodeWithTag("GeneratePlan").assertIsNotEnabled().assertIsDisplayed()
        saveRootScreenshot("freshness-expired-after-24h.png")
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "en-rUS-w412dp-h892dp-xxhdpi")
    @Test fun durationRequestIsCapturedForDocumentation() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val durationState = ActivityPlanningUIState(
            activity = "Walk around the Old Town this Wednesday for two hours",
            hasModel = true,
            forecast = saved(),
            error = PlannerError.CONFIRM_DURATION
        )
        render(durationState, darkTheme = false)

        compose.onNodeWithText(context.getString(R.string.ap_confirm)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("GeneratePlan").assertIsEnabled().assertIsDisplayed()
        saveRootScreenshot("duration-required-after-model.png", "duration-screens")

        compose.onNodeWithTag("PlannerLimits").performScrollTo().performClick()
        compose.onNodeWithTag("PlannerDuration").performScrollTo().assertIsDisplayed()
        saveRootScreenshot("duration-field-after-prompt.png", "duration-screens")

    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "en-rUS-w412dp-h892dp-xxhdpi")
    @Test fun groupProgressIsCapturedForDocumentation() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val progressState = ActivityPlanningUIState(
            activity = "Choose the driest hour for drying a canvas tent",
            hasModel = true,
            forecast = saved(),
            operation = PlannerOperation.GENERATE,
            progress = PlanProgress(1, 11)
        )
        render(progressState, darkTheme = false)
        compose.onNodeWithText(context.getString(R.string.ap_groups, 1, 11)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("CancelPlan").performScrollTo().assertIsDisplayed()
        saveRootScreenshot("comparison-groups-1-of-11.png", "duration-screens")
    }

    private fun saveRootScreenshot(name: String, directoryName: String = "freshness-screens") {
        val root = System.getenv("GITHUB_WORKSPACE")?.let(::File)
            ?: File(System.getProperty("user.dir"))
        val file = File(root, "app/build/reports/tests/$directoryName/$name")
        val directory = requireNotNull(file.parentFile)
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create ${file.parent}" }
        val bitmap = compose.runOnIdle {
            val view = checkNotNull(renderedView) { "Compose view is not attached" }
            check(view.width > 0 && view.height > 0) { "Compose view has no size" }
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
                view.draw(Canvas(it))
            }
        }
        file.outputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                "Cannot save ${file.absolutePath}"
            }
        }
        assertTrue(file.isFile && file.length() > 0L)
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
