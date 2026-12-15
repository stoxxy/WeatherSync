package com.weathersync.features.activityPlanning.presentation.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.weathersync.R
import com.weathersync.features.activityPlanning.presentation.ActivityPlanningUIState
import com.weathersync.features.activityPlanning.presentation.ActivityPlanningViewModel
import com.weathersync.features.activityPlanning.presentation.PlanConstraintInput
import com.weathersync.features.activityPlanning.presentation.PlannerError
import com.weathersync.features.activityPlanning.presentation.PlannerOperation
import com.weathersync.features.activityPlanning.presentation.ui.components.ErrorMessage
import com.weathersync.features.activityPlanning.presentation.ui.components.PlanYourActivity
import com.weathersync.features.activityPlanning.presentation.ui.components.Progress
import org.koin.androidx.compose.koinViewModel
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private const val MODEL_PAGE = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/blob/6e5c4f1e395deb959c494953478fa5cec4b8008f/gemma-4-E2B-it.litertlm"
private const val LOCATION = Manifest.permission.ACCESS_COARSE_LOCATION

@Composable
internal fun ActivityPlanningScreen(viewModel: ActivityPlanningViewModel = koinViewModel()) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    var pendingDays by rememberSaveable { mutableStateOf<Int?>(null) }
    var denied by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::importModel)
    }
    val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        if (granted) pendingDays?.let(viewModel::refresh)
        pendingDays = null
    }
    ActivityPlanningScreenContent(
        state = state,
        denied = denied,
        onImport = { context.launchSafely { picker.launch(arrayOf("*/*")) } },
        onRefresh = { days ->
            denied = false
            if (ContextCompat.checkSelfPermission(context, LOCATION) == PackageManager.PERMISSION_GRANTED) {
                viewModel.refresh(days)
            } else {
                pendingDays = days
                location.launch(LOCATION)
            }
        },
        onInput = viewModel::input,
        onLimits = viewModel::constraints,
        onGenerate = viewModel::generate,
        onCancel = viewModel::cancel
    )
}

@Composable
internal fun ActivityPlanningScreenContent(
    state: ActivityPlanningUIState,
    denied: Boolean,
    onImport: () -> Unit,
    onRefresh: (Int) -> Unit,
    onInput: (String) -> Unit,
    onLimits: (PlanConstraintInput) -> Unit,
    onGenerate: () -> Unit,
    onCancel: () -> Unit
) {
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth().verticalScroll(scroll).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Outlined.Cloud, null, tint = colors.primary, modifier = Modifier.size(20.dp))
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.labelLarge, color = colors.primary)
                }
                Text(stringResource(R.string.ap_title), style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() })
            }
            ModelSetup(state.hasModel, !state.busy) { focus.clearFocus(); onImport() }
            if (state.operation == PlannerOperation.IMPORT) Progress(state)
            val importError = state.error == PlannerError.IMPORT_FAILED || state.error == PlannerError.MODEL_MISSING
            if (importError) state.error?.let { ErrorMessage(it) }
            ForecastPanel(state, denied) { days -> focus.clearFocus(); onRefresh(days) }
            if (state.operation == PlannerOperation.REFRESH) Progress(state)
            PlanYourActivity(state, onInput, onLimits, onGenerate, onCancel)
            if (!importError) when (val error = state.error) {
                null, PlannerError.LOCATION_DISABLED, PlannerError.LOCATION_DENIED -> Unit
                PlannerError.FORECAST_EXPIRED -> if (!state.expired) ErrorMessage(error)
                else -> ErrorMessage(error)
            }
            TextButton(
                onClick = { context.open("https://open-meteo.com/") },
                modifier = Modifier.align(Alignment.CenterHorizontally)
            ) { Text(stringResource(R.string.ap_source)) }
        }
    }
}

@Composable
private fun ModelSetup(installed: Boolean, enabled: Boolean, onImport: () -> Unit) {
    val context = LocalContext.current
    if (installed) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ap_model_ready), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onImport, enabled = enabled, modifier = Modifier.testTag("ImportModel")) {
                Text(stringResource(R.string.ap_replace))
            }
        }
    } else {
        Column {
            Text(stringResource(R.string.ap_model_hint), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { context.open(MODEL_PAGE) }) { Text(stringResource(R.string.ap_get_model)) }
            OutlinedButton(onClick = onImport, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("ImportModel")) {
                Text(stringResource(R.string.ap_import))
            }
        }
    }
}

@Composable
private fun ForecastPanel(state: ActivityPlanningUIState, denied: Boolean, refresh: (Int) -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainer, shape = MaterialTheme.shapes.large) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val forecast = state.forecast
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Outlined.LocationOn, null, tint = colors.primary, modifier = Modifier.size(20.dp))
                Text(forecast?.locality?.takeIf { it.isNotBlank() } ?: stringResource(R.string.ap_local_forecast),
                    style = MaterialTheme.typography.titleSmall)
            }
            if (forecast != null) {
                val timestamp = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
                    .format(forecast.fetchedAt.atZone(ZoneId.of(forecast.zone)))
                Text(stringResource(R.string.ap_saved, forecast.days, timestamp, forecast.zone),
                    style = MaterialTheme.typography.bodySmall)
                if (state.expired || state.stale) {
                    Text(stringResource(if (state.expired) R.string.ap_expired else R.string.ap_stale),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state.expired) colors.error else colors.tertiary)
                }
            }
            Text(stringResource(R.string.ap_refresh_hint), style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (days in listOf(2, 7)) {
                    Button(
                        onClick = { refresh(days) },
                        enabled = !state.busy,
                        modifier = Modifier.weight(1f).testTag("Refresh$days")
                    ) {
                        Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp))
                        Text(stringResource(if (days == 2) R.string.ap_two_days else R.string.ap_seven_days),
                            modifier = Modifier.padding(start = 4.dp))
                    }
                }
            }
            val locationError = state.error == PlannerError.LOCATION_DISABLED
            if (denied || locationError || state.error == PlannerError.LOCATION_DENIED) {
                Text(stringResource(if (locationError) R.string.weather_location_disabled else R.string.weather_location_permission),
                    color = colors.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                TextButton(onClick = {
                    context.launchSafely {
                        context.startActivity(if (locationError) Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                            else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                    }
                }) { Text(stringResource(R.string.ap_open_settings)) }
            }
        }
    }
}

private fun Context.open(url: String) = launchSafely { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }

private inline fun Context.launchSafely(start: () -> Unit) {
    try {
        start()
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.ap_no_handler, Toast.LENGTH_LONG).show()
    }
}
