package com.weathersync.features.activityPlanning.local

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.weathersync.R
import com.weathersync.features.activityPlanning.presentation.ui.components.WeatherSource
import com.weathersync.utils.weather.weatherCodeToDescription
import org.koin.androidx.compose.koinViewModel
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun LocalPlannerScreen(
    viewModel: LocalPlannerViewModel = koinViewModel()
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var pendingRefreshDays by rememberSaveable { mutableStateOf<Int?>(null) }
    var permissionDenied by rememberSaveable { mutableStateOf(false) }
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::importModel)
    }
    val locationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val requestedDays = pendingRefreshDays
        pendingRefreshDays = null
        permissionDenied = !granted
        if (granted && requestedDays != null) {
            viewModel.refresh(requestedDays)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("On-device activity planner", style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.local_forecast_notice), style = MaterialTheme.typography.bodySmall)

        Button(
            enabled = !state.busy,
            onClick = { modelPicker.launch(arrayOf("application/octet-stream", "*/*")) }
        ) {
            Text(stringResource(if (state.hasModel) R.string.local_replace_model else R.string.local_import_model))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(2, 7).forEach { days ->
                OutlinedButton(
                    enabled = !state.busy,
                    onClick = {
                        val granted = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        ) == PackageManager.PERMISSION_GRANTED
                        if (granted) {
                            permissionDenied = false
                            viewModel.refresh(days)
                        } else {
                            pendingRefreshDays = days
                            permissionDenied = false
                            locationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                        }
                    },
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
            TextButton(onClick = {
                val intent = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${context.packageName}")
                )
                context.startActivity(intent)
            }) {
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
                    forecast.locality.ifBlank { "current location" },
                    fetchedAt
                ),
                style = MaterialTheme.typography.bodySmall
            )
        }

        Text(stringResource(R.string.local_profile), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceButton(
                selected = state.profile == ActivityProfile.GENERAL,
                text = stringResource(R.string.local_profile_general),
                onClick = { viewModel.profile(ActivityProfile.GENERAL) }
            )
            ChoiceButton(
                selected = state.profile == ActivityProfile.DRONE,
                text = stringResource(R.string.local_profile_drone),
                onClick = { viewModel.profile(ActivityProfile.DRONE) }
            )
        }

        if (state.profile == ActivityProfile.DRONE) {
            OutlinedTextField(
                value = state.droneMaxWindKmh,
                onValueChange = viewModel::droneMaxWindKmh,
                label = { Text(stringResource(R.string.local_drone_limit)) },
                isError = !state.validSafetyLimit,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Decimal,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                }),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Text(stringResource(R.string.local_drone_rules), style = MaterialTheme.typography.bodySmall)
        }

        Text(stringResource(R.string.local_backend), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceButton(
                selected = state.backend == InferenceBackend.CPU,
                text = stringResource(R.string.local_backend_cpu),
                onClick = { viewModel.backend(InferenceBackend.CPU) }
            )
            ChoiceButton(
                selected = state.backend == InferenceBackend.GPU,
                text = stringResource(R.string.local_backend_gpu),
                onClick = { viewModel.backend(InferenceBackend.GPU) }
            )
        }

        OutlinedTextField(
            value = state.activity,
            onValueChange = viewModel::input,
            label = { Text(stringResource(R.string.local_activity)) },
            supportingText = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${state.activity.length} / $MAX_ACTIVITY_LENGTH")
                    TextButton(onClick = {
                        focusManager.clearFocus()
                        keyboardController?.hide()
                    }) {
                        Text(stringResource(R.string.local_hide_keyboard))
                    }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                focusManager.clearFocus()
                keyboardController?.hide()
            }),
            minLines = 3,
            maxLines = 8,
            modifier = Modifier.fillMaxWidth()
        )

        Button(
            enabled = !state.busy && state.activity.isNotBlank() && state.validSafetyLimit,
            onClick = {
                focusManager.clearFocus()
                keyboardController?.hide()
                viewModel.generate()
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.local_generate))
        }

        if (state.busy) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator()
            }
        }

        state.warning?.let {
            Text(it, color = MaterialTheme.colorScheme.tertiary)
        }
        state.message?.let {
            Text(
                it,
                color = if (state.messageIsError) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                }
            )
        }
        state.selected?.let { hour ->
            val units = state.forecast?.data?.forecastUnits
            Text(stringResource(R.string.local_result,
                hour.time.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)),
                hour.temperature,
                units?.temp.orEmpty(),
                hour.windSpeed,
                units?.windSpeed.orEmpty(),
                hour.rainChance,
                hour.weatherCode,
                weatherCodeToDescription(hour.weatherCode)
            ), style = MaterialTheme.typography.titleMedium)
        }
        state.metrics?.let { metrics ->
            Text(stringResource(R.string.local_metrics,
                metrics.totalMs,
                metrics.initializationMs,
                metrics.firstTokenMs,
                metrics.prefillTokenCount,
                metrics.prefillTokensPerSecond,
                metrics.decodeTokenCount,
                metrics.decodeTokensPerSecond,
                metrics.peakPssMb
            ), style = MaterialTheme.typography.bodySmall)
        }

        Spacer(Modifier.height(4.dp))
        WeatherSource()
    }
}

@Composable
private fun ChoiceButton(selected: Boolean, text: String, onClick: () -> Unit) {
    if (selected) {
        Button(onClick = onClick) { Text(text) }
    } else {
        OutlinedButton(onClick = onClick) { Text(text) }
    }
}
