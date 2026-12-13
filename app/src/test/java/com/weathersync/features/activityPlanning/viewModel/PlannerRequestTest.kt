package com.weathersync.features.activityPlanning.viewModel

import com.weathersync.common.MainDispatcherRule
import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.features.activityPlanning.domain.ActivityPlanningRepository
import com.weathersync.features.activityPlanning.domain.PlanConstraints
import com.weathersync.features.activityPlanning.domain.PlanAnswer
import java.time.LocalDateTime
import com.weathersync.features.activityPlanning.presentation.ActivityPlanningIntent
import com.weathersync.features.activityPlanning.presentation.ActivityPlanningViewModel
import com.weathersync.features.activityPlanning.presentation.PlanConstraintInput
import com.weathersync.features.home.data.ObservationArea
import com.weathersync.utils.AnalyticsManager
import com.weathersync.utils.CustomResult
import com.weathersync.utils.FirebaseEvent
import com.weathersync.utils.subscription.data.SubscriptionInfoDatastore
import com.weathersync.utils.weather.limits.Limit
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PlannerRequestTest {
    @get:Rule val main = MainDispatcherRule()
    private val repository = mockk<ActivityPlanningRepository>()
    private val analytics = mockk<AnalyticsManager>(relaxed = true)
    private val forecast = Forecast(emptyList(), 2, "Wrocław", ObservationArea.from(51.11, 17.04))
    private var area: ObservationArea? = null
    private val model = MutableStateFlow("A")
    private var signedIn = true
    private var nowMillis = 0L
    private var clock = LocalDateTime.of(2026, 12, 14, 9, 59)
    private var cached = "Wrocław · 10:00" to forecast

    private fun planner(): ActivityPlanningViewModel {
        coEvery { repository.isSubscribed() } returns false
        coEvery { repository.calculateLimit(false) } returns Limit(false)
        coEvery { repository.getForecast(false) } returns forecast
        coEvery { repository.cachedForecast(false) } coAnswers { cached }
        coEvery { repository.generateRecommendations(any(), false, any(), any()) } returns PlanAnswer("Answer", LocalDateTime.MAX)
        coEvery { repository.recordTimestamp(any()) } returns Unit
        return ActivityPlanningViewModel(
            repository, analytics, mockk(relaxed = true),
            mockk<SubscriptionInfoDatastore> { every { isSubscribedFlow() } returns flowOf(false) },
            isCurrent = { signedIn }, contextKey = { model.value }, modelRevisions = model, recentArea = { area },
            elapsedMillis = { nowMillis }, now = { clock }
        ).also { it.handleIntent(ActivityPlanningIntent.Input("walking")) }
    }

    @Test fun durationAndWindMustBeUnambiguousAndOptional() {
        assertEquals(PlanConstraints(), PlanConstraintInput().parse(2))
        assertEquals(PlanConstraints(2, 10.5), PlanConstraintInput("2", "10,5").parse(2))
        for (wind in listOf("0", "-1", "x", "Infinity", "1.2.3", "1e10")) {
            assertNull(PlanConstraintInput(wind = wind).parse(7))
        }
        for (hours in listOf("0", "1.5", "49", "-1", "not a number")) {
            assertNull(PlanConstraintInput(duration = hours).parse(2))
        }
        assertEquals(PlanConstraints(49), PlanConstraintInput("49").parse(7))
    }

    @Test fun typedLimitsReachInferenceAndEditsInvalidateOutput() = runTest {
        val vm = planner()
        vm.handleIntent(ActivityPlanningIntent.SetConstraints(PlanConstraintInput("2", "10")))
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.advanceUntilIdle()
        coVerify(exactly = 1) { repository.generateRecommendations("walking", false, forecast, PlanConstraints(2, 10.0)) }
        assertEquals("Answer", vm.uiState.value.generatedText)
        vm.handleIntent(ActivityPlanningIntent.SetConstraints(PlanConstraintInput("3", "10")))
        assertNull(vm.uiState.value.generatedText)
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.advanceUntilIdle()
        vm.handleIntent(ActivityPlanningIntent.Input("cycling"))
        assertNull(vm.uiState.value.generatedText)
        assertEquals(CustomResult.None, vm.uiState.value.generationResult)
    }

    @Test fun changingSourceOrReplacingForecastWithSameLabelClearsAnswer() = runTest {
        val vm = planner()
        testScheduler.advanceUntilIdle()
        vm.handleIntent(ActivityPlanningIntent.UseSaved(true))
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.advanceUntilIdle()
        assertEquals("Answer", vm.uiState.value.generatedText)
        vm.handleIntent(ActivityPlanningIntent.UseSaved(false))
        assertNull(vm.uiState.value.generatedText)
        vm.handleIntent(ActivityPlanningIntent.UseSaved(true))
        cached = cached.first to forecast.copy(locality = "Kraków")
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.advanceUntilIdle()
        assertNull(vm.uiState.value.generatedText)
        assertFalse(vm.uiState.value.useSaved)
        assertEquals(CustomResult.Error, vm.uiState.value.generationResult)
        coVerify(exactly = 0) { repository.getForecast(any()) }
        coVerify(exactly = 1) { repository.recordTimestamp(any()) }
    }

    @Test fun pullAndDoubleTapCannotStartSecondPlanAndCancelDoesNotCharge() = runTest {
        val vm = planner()
        val answer = CompletableDeferred<String>()
        coEvery { repository.generateRecommendations(any(), any(), any(), any()) } coAnswers { PlanAnswer(answer.await(), LocalDateTime.MAX) }
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        vm.handleIntent(ActivityPlanningIntent.RefreshLimits)
        testScheduler.runCurrent()
        assertTrue(vm.uiState.value.canCancel)
        vm.handleIntent(ActivityPlanningIntent.CancelGeneration)
        answer.complete("Late reply")
        testScheduler.advanceUntilIdle()
        assertEquals(CustomResult.None, vm.uiState.value.generationResult)
        assertNull(vm.uiState.value.generatedText)
        coVerify(exactly = 1) { repository.generateRecommendations(any(), any(), any(), any()) }
        coVerify(exactly = 0) { repository.recordTimestamp(any()) }
    }

    @Test fun changedAccountDuringInferenceCannotReceivePreviousResult() = runTest {
        val vm = planner()
        val answer = CompletableDeferred<String>()
        coEvery { repository.generateRecommendations(any(), any(), any(), any()) } coAnswers { PlanAnswer(answer.await(), LocalDateTime.MAX) }
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.runCurrent()
        signedIn = false
        answer.complete("Private result")
        testScheduler.advanceUntilIdle()
        assertNull(vm.uiState.value.generatedText)
        assertNull(vm.uiState.value.savedLabel)
        assertEquals("", vm.uiState.value.activityTextFieldState.value)
        coVerify(exactly = 0) { repository.recordTimestamp(any()) }
    }

    @Test fun modelReplacementDiscardsPreviousAdviceButRetainsDraft() = runTest {
        val vm = planner()
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.advanceUntilIdle()
        assertEquals("Answer", vm.uiState.value.generatedText)
        model.value = "B"
        testScheduler.advanceUntilIdle()
        assertNull(vm.uiState.value.generatedText)
        assertEquals("walking", vm.uiState.value.activityTextFieldState.value)
    }

    @Test fun savedForecastStillRequiresAllowanceAndBlankReplyNeverCharges() = runTest {
        val vm = planner()
        testScheduler.advanceUntilIdle()
        vm.handleIntent(ActivityPlanningIntent.UseSaved(true))
        coEvery { repository.calculateLimit(false) } throws java.io.IOException()
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.advanceUntilIdle()
        assertEquals(CustomResult.Error, vm.uiState.value.generationResult)
        coVerify(exactly = 0) { repository.generateRecommendations(any(), any(), any(), any()) }
        coEvery { repository.calculateLimit(false) } returns Limit(false)
        coEvery { repository.generateRecommendations(any(), any(), any(), any()) } returns PlanAnswer(" ", LocalDateTime.MAX)
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.advanceUntilIdle()
        assertEquals(CustomResult.Error, vm.uiState.value.generationResult)
        assertNull(vm.uiState.value.generatedText)
        coVerify(exactly = 0) { repository.recordTimestamp(any()) }
    }

    @Test fun differentAreaClearsLiveAnswerButAllowsExplicitSavedForecast() = runTest {
        val vm = planner()
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.advanceUntilIdle()
        assertEquals("Answer", vm.uiState.value.generatedText)
        area = ObservationArea.from(52.23, 21.01)
        vm.onResume()
        testScheduler.advanceUntilIdle()
        assertNull(vm.uiState.value.generatedText)
        vm.handleIntent(ActivityPlanningIntent.UseSaved(true))
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.advanceUntilIdle()
        assertEquals("Answer", vm.uiState.value.generatedText)
        coVerify(exactly = 1) { repository.getForecast(false) }
    }

    @Test fun passedStartBlocksRetryBeforeTheQuotaWindowExpires() = runTest {
        val vm = planner()
        val answer = PlanAnswer("No date parsing", clock.plusMinutes(1))
        coEvery { repository.generateRecommendations(any(), any(), any(), any()) } returns answer
        coEvery { repository.recordTimestamp(any()) } throws java.io.IOException()
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.retrySave)
        clock = answer.firstStart.plusSeconds(1)
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.advanceUntilIdle()
        assertFalse(vm.uiState.value.retrySave)
        assertNull(vm.uiState.value.generatedText)
        coVerify(exactly = 1) { repository.recordTimestamp(any()) }
        coVerify(exactly = 1) { repository.generateRecommendations(any(), any(), any(), any()) }
    }

    @Test fun lateConfirmationDoesNotPublishAnExpiredPlan() = runTest {
        val vm = planner()
        val answer = PlanAnswer("No date parsing", clock.plusMinutes(1))
        coEvery { repository.generateRecommendations(any(), any(), any(), any()) } returns answer
        coEvery { repository.recordTimestamp(any()) } coAnswers { clock = answer.firstStart.plusSeconds(1) }
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.advanceUntilIdle()
        assertFalse(vm.uiState.value.retrySave)
        assertNull(vm.uiState.value.generatedText)
        assertEquals(CustomResult.Error, vm.uiState.value.generationResult)
        coVerify(exactly = 1) { repository.recordTimestamp(any()) }
    }

    @Test fun resumeClearsExpiredPublishedAndPendingPlans() = runTest {
        for (failWrite in listOf(false, true)) {
            val vm = planner()
            val answer = PlanAnswer("No date parsing", clock.plusMinutes(1))
            coEvery { repository.generateRecommendations(any(), any(), any(), any()) } returns answer
            if (failWrite) coEvery { repository.recordTimestamp(any()) } throws java.io.IOException()
            vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
            testScheduler.advanceUntilIdle()
            assertEquals(failWrite, vm.uiState.value.retrySave)
            if (!failWrite) assertEquals(answer.text, vm.uiState.value.generatedText)
            clock = answer.firstStart.plusSeconds(1)
            vm.onResume()
            testScheduler.advanceUntilIdle()
            assertNull(vm.uiState.value.generatedText)
            assertNull(vm.uiState.value.firstStart)
            assertFalse(vm.uiState.value.retrySave)
        }
    }

    @Test fun expiredReceiptIsNeverWrittenAgain() = runTest {
        val vm = planner()
        coEvery { repository.recordTimestamp(any()) } throws java.io.IOException()
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.retrySave)
        nowMillis += java.util.concurrent.TimeUnit.HOURS.toMillis(6)
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.advanceUntilIdle()
        assertFalse(vm.uiState.value.retrySave)
        assertNull(vm.uiState.value.generatedText)
        coVerify(exactly = 1) { repository.recordTimestamp(any()) }
        coVerify(exactly = 1) { repository.generateRecommendations(any(), any(), any(), any()) }
    }

    @Test fun ambiguousWriteRetriesSameIdWithoutNewInferenceOrLossToAnalytics() = runTest {
        val vm = planner()
        val ids = mutableListOf<UUID>()
        coEvery { repository.recordTimestamp(capture(ids)) } coAnswers {
            if (ids.size == 1) throw java.io.IOException()
            Unit
        }
        coEvery { analytics.logEvent(FirebaseEvent.PLAN_ACTIVITIES, true) } throws IllegalStateException()
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.retrySave)
        assertNull(vm.uiState.value.generatedText)
        vm.handleIntent(ActivityPlanningIntent.GenerateRecommendations)
        testScheduler.advanceUntilIdle()
        assertEquals("Answer", vm.uiState.value.generatedText)
        assertEquals(CustomResult.Success, vm.uiState.value.generationResult)
        assertEquals(2, ids.size)
        assertEquals(ids.first(), ids.last())
        coVerify(exactly = 1) { repository.generateRecommendations(any(), any(), any(), any()) }
    }
}
