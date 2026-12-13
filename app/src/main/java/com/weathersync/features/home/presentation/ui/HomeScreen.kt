package com.weathersync.features.home.presentation.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.weathersync.BuildConfig
import com.weathersync.R
import com.weathersync.common.ui.ConstrainedComponent
import com.weathersync.common.ui.LocalSnackbarController
import com.weathersync.common.ui.NextGenerationComponent
import com.weathersync.common.ui.backgroundBrush
import com.weathersync.features.home.data.tipCount
import com.weathersync.features.home.presentation.HomeIntent
import com.weathersync.features.home.presentation.HomeUIState
import com.weathersync.features.home.presentation.HomeViewModel
import com.weathersync.features.home.presentation.LocationRequester
import com.weathersync.features.home.presentation.ui.components.CurrentWeatherComposable
import com.weathersync.features.home.presentation.ui.components.RecommendedActivitiesComposable
import com.weathersync.features.home.presentation.ui.components.WhatToWearComposable
import com.weathersync.ui.HomeUIEvent
import com.weathersync.ui.theme.WeatherSyncTheme
import com.weathersync.utils.ads.AdBannerType
import com.weathersync.utils.ads.BannerAdView
import com.weathersync.utils.isInProgress
import com.weathersync.utils.isNone
import com.weathersync.utils.weather.limits.Limit
import java.time.Instant
import java.util.Date
import org.koin.androidx.compose.koinViewModel

@Composable
fun HomeScreen(
    viewModel: HomeViewModel = koinViewModel(),
    onNavigateToPremium: () -> Unit = {}
) {
    val snackbarController = LocalSnackbarController.current
    val uiState by viewModel.uiState.collectAsState()
    val showBannerAds by viewModel.showBannerAds.collectAsState()
    LaunchedEffect(viewModel) {
        viewModel.uiEvent.collect { event ->
            when (event) {
                is HomeUIEvent.ShowSnackbar -> snackbarController.showSnackbar(event.message)
                is HomeUIEvent.NavigateToPremium -> onNavigateToPremium()
            }
        }
    }
    val refresh = LocationRequester(
        hasWeather = uiState.currentWeather != null,
        onPermissionMissing = { viewModel.handleIntent(HomeIntent.ReadSavedWeather) },
        onPermissionGranted = { viewModel.handleIntent(HomeIntent.GetCurrentWeather) },
        onRefresh = { viewModel.handleIntent(HomeIntent.RefreshCurrentWeather) }
    )
    HomeScreenContent(
        uiState = uiState,
        showBannerAds = showBannerAds,
        onIntent = { if (it == HomeIntent.RefreshCurrentWeather) refresh() else viewModel.handleIntent(it) }
    )
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreenContent(
    uiState: HomeUIState,
    showBannerAds: Boolean?,
    onIntent: (HomeIntent) -> Unit
) {
    val formattedNextUpdateTime = uiState.formattedNextUpdateTime
    val suggestions = uiState.suggestions
    val waitingForWeather = uiState.currentWeatherFetchResult.isInProgress() ||
        uiState.currentWeatherRefreshResult.isInProgress() ||
        (uiState.currentWeatherFetchResult.isNone() && uiState.currentWeatherRefreshResult.isNone())
    val hasAdvice = (suggestions?.tipCount() ?: 0) > 0
    val waitingForAdvice = waitingForWeather || uiState.suggestionsGenerationResult.isInProgress()
    val noSavedAdvice = !waitingForAdvice && !hasAdvice && uiState.weatherIssue == null &&
        uiState.suggestionsError == null && uiState.limit.isReached
    val showAdviceLoading = !hasAdvice && uiState.weatherIssue == null && uiState.suggestionsError == null && waitingForAdvice
    PullToRefreshBox(
        isRefreshing = uiState.currentWeatherRefreshResult.isInProgress(),
        onRefresh = { onIntent(HomeIntent.RefreshCurrentWeather) },
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()) {
        ConstrainedComponent {
            formattedNextUpdateTime?.let {
                NextGenerationComponent(
                    nextUpdateTime = stringResource(id = R.string.home_next_automatic_update_time, it),
                    upgradePrompt = {}
                )
            }
            if (uiState.showingSavedWeather) {
                Text(stringResource(R.string.local_saved_conditions, uiState.currentWeather?.time.orEmpty()))
            }
            CurrentWeatherComposable(
                weather = uiState.currentWeather,
                isFetchInProgress = uiState.currentWeather == null && waitingForWeather)
            uiState.weatherIssue?.let { issue ->
                Text(stringResource(issue.message))
                if (BuildConfig.DEBUG) {
                    Text("${issue.stage.name}/${issue.code}", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { onIntent(HomeIntent.RefreshCurrentWeather) }) {
                    Text(stringResource(R.string.home_retry_update))
                }
            }
            uiState.suggestionsError?.let { Text(stringResource(it)) }
            if (noSavedAdvice) Text(stringResource(R.string.home_no_saved_advice))
            if (showAdviceLoading || !suggestions?.recommendedActivities.isNullOrEmpty() ||
                !suggestions?.unrecommendedActivities.isNullOrEmpty()) RecommendedActivitiesComposable(
                recommendedActivities = suggestions?.recommendedActivities,
                unrecommendedActivities = suggestions?.unrecommendedActivities,
                isGenerationSuccessful = hasAdvice
            )
            if (showBannerAds == true) BannerAdView(adBannerType = AdBannerType.Home)
            if (showAdviceLoading || !suggestions?.whatToBring.isNullOrEmpty()) WhatToWearComposable(
                recommendations = suggestions?.whatToBring,
                isGenerationSuccessful = hasAdvice
            )
        }
    }
}

@Preview//(device = "spec:id=reference_tablet,shape=Normal,width=1280,height=800,unit=dp,dpi=240")
@Composable
fun HomeScreenPreview() {
    WeatherSyncTheme {
        Surface {
            HomeScreenContent(
                uiState = HomeUIState(
                    formattedNextUpdateTime = "05:44",
                    limit = Limit(isReached = true, nextUpdateDateTime = Date.from(Instant.now().plusSeconds(24*60*60)))
                ),
                showBannerAds = true,
                onIntent = {}
            )
        }
    }
}
