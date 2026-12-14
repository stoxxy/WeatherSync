package com.weathersync.features.activityPlanning.presentation.ui.components

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.weathersync.R
import com.weathersync.features.activityPlanning.presentation.ActivityPlanningUIState
import com.weathersync.features.activityPlanning.presentation.PlanConstraintInput
import com.weathersync.features.activityPlanning.presentation.PlannerError
import com.weathersync.features.activityPlanning.presentation.PlannerOperation
import com.weathersync.features.activityPlanning.presentation.maxActivityInputLength
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle

@Composable
internal fun PlanYourActivity(
    state: ActivityPlanningUIState,
    onInput: (String) -> Unit,
    onLimits: (PlanConstraintInput) -> Unit,
    onGenerate: () -> Unit,
    onCancel: () -> Unit
) {
    val focus = LocalFocusManager.current
    val error = state.activity.length > maxActivityInputLength
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = state.activity,
            onValueChange = onInput,
            label = { Text(stringResource(R.string.ap_activity)) },
            placeholder = { Text(stringResource(R.string.ap_example)) },
            enabled = !state.busy,
            isError = error,
            minLines = 2,
            maxLines = 6,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            modifier = Modifier.fillMaxWidth().testTag("ActivityTextField")
        )
        var expanded by rememberSaveable { mutableStateOf(false) }
        val visible = expanded || state.constraints != PlanConstraintInput()
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(
                enabled = !state.busy,
                onClick = {
                    focus.clearFocus()
                    if (visible) onLimits(PlanConstraintInput())
                    expanded = !visible
                },
                modifier = Modifier.weight(1f, fill = false).testTag("PlannerLimits")
            ) {
                Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp))
                Text(stringResource(if (visible) R.string.ap_clear_limits else R.string.ap_limits),
                    Modifier.padding(start = 6.dp))
            }
            Text("${state.activity.length} / $maxActivityInputLength", style = MaterialTheme.typography.bodySmall,
                color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (visible) Constraints(state.constraints, state.forecast?.days ?: 7, !state.busy, onLimits)
        if (state.operation == PlannerOperation.GENERATE) {
            Progress(state)
            OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().testTag("CancelPlan")) {
                Text(stringResource(android.R.string.cancel))
            }
        } else {
            Button(
                onClick = { focus.clearFocus(); onGenerate() },
                enabled = state.canGenerate,
                modifier = Modifier.fillMaxWidth().testTag("GeneratePlan")
            ) {
                Text(stringResource(R.string.ap_generate), Modifier.padding(vertical = 5.dp))
            }
        }
    }
    state.result?.takeIf { it.isNotBlank() }?.let { Result(it, state.firstStart) }
}

@Composable
internal fun Progress(state: ActivityPlanningUIState) {
    val step = state.progress
    val message = when (state.operation) {
        PlannerOperation.IMPORT -> stringResource(R.string.ap_importing)
        PlannerOperation.REFRESH -> stringResource(R.string.ap_refreshing)
        PlannerOperation.GENERATE -> when {
            step == null -> stringResource(R.string.ap_generating)
            step.groups == 1 -> stringResource(R.string.ap_final)
            else -> stringResource(R.string.ap_groups, step.group, step.groups)
        }
        null -> return
    }
    Column(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(message, style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(Modifier.fillMaxWidth().testTag("ActivityPlannerProgress"))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Result(answer: String, firstStart: LocalDateTime?) {
    val request = remember { BringIntoViewRequester() }
    LaunchedEffect(answer) {
        withFrameNanos { }
        request.bringIntoView()
    }
    Surface(
        modifier = Modifier.fillMaxWidth().bringIntoViewRequester(request)
            .semantics { liveRegion = LiveRegionMode.Polite }.testTag("PlanResult"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val heading = stringResource(R.string.ap_result)
            val weekday = firstStart?.dayOfWeek?.getDisplayName(TextStyle.FULL, LocalConfiguration.current.locales[0])
            Text(if (weekday == null) heading else "$heading · $weekday", style = MaterialTheme.typography.titleSmall)
            for (window in answer.split("\n\n")) {
                val header = window.substringBefore('\n')
                val timing = header.substringBefore(" · ")
                val measurements = header.substringAfter(" · ", "")
                val explanation = window.substringAfter('\n', "")
                Text(timing, style = MaterialTheme.typography.headlineSmall)
                if (measurements.isNotEmpty()) Text(measurements, style = MaterialTheme.typography.bodyLarge)
                if (explanation.isNotEmpty()) Text(explanation, style = MaterialTheme.typography.bodyMedium)
            }
            Text(stringResource(R.string.ap_values), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun ErrorMessage(error: PlannerError) {
    val message = when (error) {
        PlannerError.IMPORT_FAILED -> R.string.ap_import_error
        PlannerError.REFRESH_FAILED -> R.string.ap_refresh_error
        PlannerError.LOCATION_DENIED -> R.string.weather_location_permission
        PlannerError.LOCATION_DISABLED -> R.string.weather_location_disabled
        PlannerError.NO_FIX -> R.string.weather_location_no_fix
        PlannerError.MODEL_MISSING -> R.string.ap_model_missing
        PlannerError.MEMORY -> R.string.ap_memory
        PlannerError.RUNTIME -> R.string.ap_runtime
        PlannerError.FORECAST_EXPIRED -> R.string.ap_expired
        PlannerError.CONFIRM_DURATION -> R.string.ap_confirm
        PlannerError.NO_WINDOW -> R.string.ap_none
        PlannerError.TOO_DETAILED -> R.string.ap_detailed
        PlannerError.NO_SUGGESTION -> R.string.ap_no_suggestion
        PlannerError.GENERATION_FAILED -> R.string.ap_failed
    }
    Text(stringResource(message), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("PlannerError"))
}

@Composable
private fun Constraints(input: PlanConstraintInput, days: Int, enabled: Boolean, change: (PlanConstraintInput) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.ap_limits_hint), style = MaterialTheme.typography.bodySmall)
        LimitField("PlannerDuration", R.string.ap_duration, input.duration, enabled, KeyboardType.Number,
            if (input.durationValid(days)) null else stringResource(R.string.ap_duration_error, days * 24)) {
            change(input.copy(duration = it))
        }
        LimitField("PlannerWind", R.string.ap_wind, input.wind, enabled, KeyboardType.Decimal,
            if (input.windValid()) null else stringResource(R.string.ap_wind_error)) {
            change(input.copy(wind = it))
        }
        LimitField("PlannerFeels", R.string.ap_feels, input.feelsAbove, enabled, KeyboardType.Text,
            if (input.temperatureValid()) null else stringResource(R.string.ap_temp_error)) {
            change(input.copy(feelsAbove = it))
        }
        Text(stringResource(R.string.ap_zone, ZoneId.systemDefault().id), style = MaterialTheme.typography.bodySmall)
        TimeBound(R.string.ap_from, input.from, enabled) { change(input.copy(from = it)) }
        TimeBound(R.string.ap_until, input.until, enabled, input.from, input.duration.trim().toIntOrNull()) {
            change(input.copy(until = it))
        }
        if (!input.rangeValid()) Text(stringResource(R.string.ap_range_error), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun LimitField(
    tag: String, label: Int, value: String, enabled: Boolean,
    keyboard: KeyboardType, error: String?, update: (String) -> Unit
) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = value, onValueChange = update,
        label = { Text(stringResource(label)) },
        isError = error != null,
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard,
            imeAction = if (keyboard == KeyboardType.Text) ImeAction.Done else ImeAction.Next),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        modifier = Modifier.fillMaxWidth().testTag(tag)
    )
    if (error != null) Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun TimeBound(
    label: Int, iso: String?, enabled: Boolean,
    from: String? = null, hours: Int? = null, select: (String?) -> Unit
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val current = iso?.let { LocalDateTime.parse(it) }
    val title = stringResource(label)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(enabled = enabled, modifier = Modifier.weight(1f), onClick = {
            focus.clearFocus()
            val start = current ?: from?.let { LocalDateTime.parse(it).plusHours((hours ?: 1).coerceIn(1, 168).toLong()) }
                ?: LocalDateTime.now().plusHours(1).withMinute(0)
            DatePickerDialog(context, { _, year, month, day ->
                TimePickerDialog(context, { _, hour, minute ->
                    select(LocalDateTime.of(year, month + 1, day, hour, minute).toString())
                }, start.hour, start.minute, DateFormat.is24HourFormat(context)).show()
            }, start.year, start.monthValue - 1, start.dayOfMonth).show()
        }) {
            Text(if (current == null) title else "$title · ${current.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))}")
        }
        if (current != null) TextButton(enabled = enabled, onClick = { select(null) }) {
            Text(stringResource(R.string.ap_clear))
        }
    }
}
