package com.weathersync.features.activityPlanning.presentation.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.weathersync.R
import com.weathersync.common.ui.ConstrainedComponent
import com.weathersync.common.ui.LocalSnackbarController
import com.weathersync.common.ui.NextGenerationComponent
import com.weathersync.common.ui.TextFieldState
import com.weathersync.common.ui.UIText
import com.weathersync.common.ui.UpgradeToPremium
import com.weathersync.features.activityPlanning.local.ActivityProfile
import com.weathersync.features.activityPlanning.local.InferenceBackend
import com.weathersync.features.activityPlanning.local.LocalPlannerUiState
import com.weathersync.features.activityPlanning.local.LocalPlannerViewModel
import com.weathersync.features.activityPlanning.local.MAX_ACTIVITY_LENGTH
import com.weathersync.features.activityPlanning.presentation.ActivityPlanningIntent
import com.weathersync.features.activityPlanning.presentation.ActivityPlanningUIState
import com.weathersync.features.activityPlanning.presentation.ActivityPlanningViewModel
import com.weathersync.features.activityPlanning.presentation.ui.components.PlanYourActivityComposable
import com.weathersync.ui.ActivityPlanningUIEvent
import com.weathersync.ui.theme.WeatherSyncTheme
import com.weathersync.utils.ads.AdBannerType
import com.weathersync.utils.ads.BannerAdView
import com.weathersync.utils.isInProgress
import com.weathersync.utils.weather.weatherCodeToDescription
import com.weathersync.utils.weather.limits.Limit
import kotlinx.coroutines.flow.collectLatest
import org.koin.androidx.compose.koinViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date

@Composable
fun ActivityPlanningScreen(
    viewModel: ActivityPlanningViewModel,
    onNavigateToPremium: () -> Unit = {}
) {
    val snackbarController = LocalSnackbarController.current
    val uiState by viewModel.uiState.collectAsState()
    val showBannerAds by viewModel.showBannerAds.collectAsState()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onResume() }
    LaunchedEffect(viewModel) {
        viewModel.uiEvent.collectLatest { event ->
            when (event) {
                is ActivityPlanningUIEvent.ShowSnackbar -> { snackbarController.showSnackbar(event.message) }
                is ActivityPlanningUIEvent.NavigateToPremium -> onNavigateToPremium()
            }
        }
    }
    ActivityPlanningScreenContent(
        uiState = uiState,
        showBannerAds = showBannerAds,
        onIntent = viewModel::handleIntent
    )
}

/**
 * Experimental screen retained for comparison with the original planner.
 */
@Composable
internal fun ActivityPlanningScreen(
    localViewModel: LocalPlannerViewModel = koinViewModel()
) {
    val state by localViewModel.uiState.collectAsState()
    val context = LocalContext.current
    var pendingRefreshDays by rememberSaveable { mutableStateOf<Int?>(null) }
    var permissionDenied by rememberSaveable { mutableStateOf(false) }

    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(localViewModel::importModel)
    }
    val locationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val requestedDays = pendingRefreshDays
        pendingRefreshDays = null
        permissionDenied = !granted
        if (granted && requestedDays != null) localViewModel.refresh(requestedDays)
    }

    OnDeviceActivityPlanningScreenContent(
        state = state,
        permissionDenied = permissionDenied,
        onImportModel = { modelPicker.launch(arrayOf("application/octet-stream", "*/*")) },
        onRefreshForecast = { days ->
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                permissionDenied = false
                localViewModel.refresh(days)
            } else {
                pendingRefreshDays = days
                permissionDenied = false
                locationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
        },
        onOpenSettings = {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${context.packageName}")
                )
            )
        },
        onProfileChanged = localViewModel::profile,
        onDroneWindChanged = localViewModel::droneMaxWindKmh,
        onActivityChanged = localViewModel::input,
        onGenerate = {
            // CPU was roughly twice as fast as GPU for the tested one-shot workload on Galaxy A34.
            localViewModel.backend(InferenceBackend.CPU)
            localViewModel.generate()
        }
    )
}

@Composable
internal fun OnDeviceActivityPlanningScreenContent(
    state: LocalPlannerUiState,
    permissionDenied: Boolean,
    onImportModel: () -> Unit,
    onRefreshForecast: (Int) -> Unit,
    onOpenSettings: () -> Unit,
    onProfileChanged: (ActivityProfile) -> Unit,
    onDroneWindChanged: (String) -> Unit,
    onActivityChanged: (String) -> Unit,
    onGenerate: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val forecastDays = state.forecast?.days
    val output = state.selected?.let { hour ->
        val units = state.forecast?.data?.forecastUnits
        stringResource(
            R.string.local_result,
            hour.time.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)),
            hour.temperature,
            units?.temp.orEmpty(),
            hour.windSpeed,
            units?.windSpeed.orEmpty(),
            hour.rainChance,
            hour.weatherCode,
            weatherCodeToDescription(hour.weatherCode)
        )
    }

    ConstrainedComponent(
        spacedBy = 12.dp,
        modifier = Modifier.imePadding()
    ) {
        Text(stringResource(R.string.local_on_device_ai), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.local_forecast_notice), style = MaterialTheme.typography.bodySmall)

        Button(
            enabled = !state.busy,
            onClick = onImportModel
        ) {
            Text(
                stringResource(
                    if (state.hasModel) R.string.local_replace_model else R.string.local_import_model
                )
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(2, 7).forEach { days ->
                OutlinedButton(
                    enabled = !state.busy,
                    onClick = { onRefreshForecast(days) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.local_refresh, days))
                }
            }
        }

        if (permissionDenied) {
            Text(
                stringResource(R.string.local_location_permission_required),
                color = MaterialTheme.colorScheme.error
            )
            TextButton(onClick = onOpenSettings) {
                Text(stringResource(R.string.local_open_settings))
            }
        }

        state.forecast?.let { forecast ->
            val fetchedAt = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
                .format(forecast.fetchedAt.atZone(ZoneId.of(forecast.zone)))
            Text(
                stringResource(
                    R.string.local_saved_forecast,
                    forecast.days,
                    forecast.locality.ifBlank { stringResource(R.string.local_current_location) },
                    fetchedAt
                ),
                style = MaterialTheme.typography.bodySmall
            )
        }

        Text(stringResource(R.string.local_profile), style = MaterialTheme.typography.titleLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfileButton(
                selected = state.profile == ActivityProfile.GENERAL,
                text = stringResource(R.string.local_profile_general),
                onClick = { onProfileChanged(ActivityProfile.GENERAL) }
            )
            ProfileButton(
                selected = state.profile == ActivityProfile.DRONE,
                text = stringResource(R.string.local_profile_drone),
                onClick = { onProfileChanged(ActivityProfile.DRONE) }
            )
        }

        if (state.profile == ActivityProfile.DRONE) {
            OutlinedTextField(
                value = state.droneMaxWindKmh,
                onValueChange = onDroneWindChanged,
                label = { Text(stringResource(R.string.local_drone_limit)) },
                isError = !state.validSafetyLimit,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                }),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Text(stringResource(R.string.local_drone_rules), style = MaterialTheme.typography.bodySmall)
        }

        PlanYourActivityComposable(
            textFieldState = TextFieldState(
                value = state.activity,
                error = if (state.activity.isBlank()) null else UIText.Empty
            ),
            isInProgress = state.busy,
            refreshing = state.busy,
            forecastDays = forecastDays,
            output = output,
            maxInputLength = MAX_ACTIVITY_LENGTH,
            generationEnabled = state.hasModel && state.forecast != null && state.validSafetyLimit,
            onIntent = { intent ->
                when (intent) {
                    is ActivityPlanningIntent.Input -> onActivityChanged(intent.text)
                    ActivityPlanningIntent.GenerateRecommendations -> {
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        onGenerate()
                    }
                    is ActivityPlanningIntent.SetConstraints,
                    ActivityPlanningIntent.RestorePlan,
                    ActivityPlanningIntent.CancelGeneration,
                    is ActivityPlanningIntent.UseSaved,
                    ActivityPlanningIntent.NavigateToPremium,
                    ActivityPlanningIntent.RefreshLimits -> Unit
                }
            }
        )

        state.warning?.let { warning ->
            Text(warning, color = MaterialTheme.colorScheme.tertiary)
        }
        state.message?.let { message ->
            Text(
                message,
                color = if (state.messageIsError) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                }
            )
        }
        state.metrics?.let { metrics ->
            Text(
                stringResource(
                    R.string.local_metrics,
                    metrics.totalMs,
                    metrics.initializationMs,
                    metrics.firstTokenMs,
                    metrics.prefillTokenCount,
                    metrics.prefillTokensPerSecond,
                    metrics.decodeTokenCount,
                    metrics.decodeTokensPerSecond,
                    metrics.peakPssMb
                ),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun ProfileButton(selected: Boolean, text: String, onClick: () -> Unit) {
    if (selected) {
        Button(onClick = onClick) { Text(text) }
    } else {
        OutlinedButton(onClick = onClick) { Text(text) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityPlanningScreenContent(
    uiState: ActivityPlanningUIState,
    showBannerAds: Boolean?,
    onIntent: (ActivityPlanningIntent) -> Unit
) {
    val formattedNextGenerationTime = uiState.formattedNextGenerationTime
    val output = uiState.generatedText
    PullToRefreshBox(isRefreshing = uiState.limitsRefreshResult.isInProgress() && !uiState.generationResult.isInProgress(),
        onRefresh = { onIntent(ActivityPlanningIntent.RefreshLimits) }) {
        ConstrainedComponent {
            formattedNextGenerationTime?.let {
                NextGenerationComponent(nextUpdateTime = stringResource(id = R.string.next_generation_available_at, it)) {
                    if (showBannerAds == true) UpgradeToPremium(onClick = { onIntent(ActivityPlanningIntent.NavigateToPremium) })
                }
            }
            uiState.restorablePlanLabel?.takeUnless { uiState.generationResult.isInProgress() }?.let { label ->
                TextButton(onClick = { onIntent(ActivityPlanningIntent.RestorePlan) }) {
                    Text(stringResource(R.string.planner_restore_plan, label))
                }
            }
            uiState.savedLabel?.takeUnless { uiState.generationResult.isInProgress() }?.let { label ->
                if (uiState.useSaved) {
                    Text(stringResource(R.string.planner_saved_source, label), style = MaterialTheme.typography.bodySmall)
                }
                TextButton(
                    enabled = !uiState.limitsRefreshResult.isInProgress(),
                    onClick = { onIntent(ActivityPlanningIntent.UseSaved(!uiState.useSaved)) }
                ) {
                    Text(if (uiState.useSaved) stringResource(R.string.planner_use_live)
                        else stringResource(R.string.local_use_snapshot, label))
                }
            }
            PlanYourActivityComposable(
                textFieldState = uiState.activityTextFieldState,
                isInProgress = uiState.generationResult.isInProgress(),
                refreshing = uiState.limitsRefreshResult.isInProgress(),
                forecastDays = uiState.forecastDays,
                constraintInput = uiState.constraintInput,
                canCancel = uiState.canCancel,
                progress = uiState.progress,
                retrySave = uiState.retrySave,
                useSaved = uiState.useSaved,
                liveSource = uiState.outputSource?.takeUnless { uiState.useSaved },
                output = output,
                onIntent = onIntent
            )
            if (showBannerAds == true) BannerAdView(adBannerType = AdBannerType.ActivityPlanning)
        }
    }
}

@Preview
@Composable
fun ActivityPlanningScreenContentPreview() {
    WeatherSyncTheme {
        Surface {
            ActivityPlanningScreenContent(
                showBannerAds = true,
                uiState = ActivityPlanningUIState(
                    generatedText = "Generated suggestions".repeat(30),
                    limit = Limit(isReached = true, nextUpdateDateTime = Date.from(Instant.now().plusSeconds(24*60*60)))
                ),
                onIntent = {}
            )
        }
    }
}
