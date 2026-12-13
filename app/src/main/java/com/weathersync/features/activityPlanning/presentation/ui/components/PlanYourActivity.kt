package com.weathersync.features.activityPlanning.presentation.ui.components

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import com.weathersync.R
import com.weathersync.common.ui.CustomButton
import com.weathersync.common.ui.CustomCircularProgressIndicator
import com.weathersync.common.ui.TextFieldState
import com.weathersync.common.ui.UIText
import com.weathersync.common.ui.openLinkInBrowser
import com.weathersync.features.activityPlanning.presentation.ActivityPlanningIntent
import com.weathersync.features.activityPlanning.presentation.maxActivityInputLength
import com.weathersync.features.activityPlanning.presentation.PlanConstraintInput
import com.weathersync.features.activityPlanning.ForecastDays
import com.weathersync.features.activityPlanning.domain.PlanProgress
import com.weathersync.features.home.presentation.ui.components.CommonHomeComponent
import com.weathersync.ui.theme.WeatherSyncTheme

@Composable
fun PlanYourActivityComposable(
    textFieldState: TextFieldState,
    isInProgress: Boolean,
    refreshing: Boolean,
    forecastDays: Int?,
    output: String?,
    maxInputLength: Int = maxActivityInputLength,
    generationEnabled: Boolean = true,
    constraintInput: PlanConstraintInput? = null,
    canCancel: Boolean = false,
    progress: PlanProgress? = null,
    retrySave: Boolean = false,
    useSaved: Boolean = false,
    liveSource: String? = null,
    onIntent: (ActivityPlanningIntent) -> Unit
) {
    val horizontalDividerPadding = dimensionResource(id = R.dimen.horizontal_divider_padding)
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val text = textFieldState.value
    val inputError = textFieldState.error
    val days = forecastDays ?: ForecastDays.PREMIUM.days
    val valid = constraintInput == null || constraintInput.parse(days) != null
    val isErrorNotEmpty = inputError != null && inputError !is UIText.Empty
    CommonHomeComponent(titleRes = R.string.plan_your_activities) {
        if (!isInProgress) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { onIntent(ActivityPlanningIntent.Input(it)) },
                    isError = isErrorNotEmpty,
                    maxLines = 13,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        focusManager.clearFocus()
                        keyboardController?.hide()
                    }),
                    supportingText = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            // error will not be displayed if no input was made
                            if (isErrorNotEmpty) {
                                Text(text = inputError!!.asString(context),
                                    modifier = Modifier.weight(0.5f))
                            }
                            Text(text = "${text.length} / $maxInputLength",
                                modifier = Modifier.weight(1f),
                                textAlign = TextAlign.End)
                            TextButton(onClick = {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                            }) {
                                Text(stringResource(R.string.local_hide_keyboard))
                            }
                        }
                    },
                    placeholder = {
                        Text(text = stringResource(id = R.string.activity_text_field_placeholder),
                            style = TextStyle(
                                color = MaterialTheme.colorScheme.onBackground.copy(0.5f),
                            )
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ActivityTextField"),
                )
            }
            constraintInput?.let { fields ->
                PlanConstraintFields(fields, days) { onIntent(ActivityPlanningIntent.SetConstraints(it)) }
            }
            CustomButton(enabled = inputError is UIText.Empty && valid && !refreshing && generationEnabled,
                text = stringResource(if (retrySave) R.string.planner_retry_save else R.string.find_optimal_times),
                onClick = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    onIntent(ActivityPlanningIntent.GenerateRecommendations)
                })
            if (!output.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(horizontalDividerPadding))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(modifier = Modifier.fillMaxWidth(0.8f))
                }
                Spacer(modifier = Modifier.height(horizontalDividerPadding))
                liveSource?.takeIf { it.isNotBlank() }?.let {
                    Text(stringResource(R.string.planner_live_source, it), style = MaterialTheme.typography.bodySmall)
                }
                if (constraintInput != null) {
                    Text(stringResource(R.string.planner_hourly_values), style = MaterialTheme.typography.bodySmall)
                }
                Text(text = output,
                    style = TextStyle(
                        fontSize = 15.sp
                    ))
            }
            if (forecastDays != null) RecommendationsWarning(forecastDays, useSaved)
        } else {
            Text(text = stringResource(if (retrySave) R.string.planner_saving else R.string.planning_activities))
            Spacer(modifier = Modifier.height(12.dp))
            CustomCircularProgressIndicator(modifier = Modifier.testTag("ActivityPlannerProgress"))
            if (canCancel) {
                progress?.let {
                    Text(if (it.groups == 1) stringResource(R.string.planner_final_comparison)
                        else stringResource(R.string.planner_group_progress, it.group, it.groups))
                }
                TextButton(onClick = { onIntent(ActivityPlanningIntent.CancelGeneration) }) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        }
    }
}

@Composable
private fun PlanConstraintFields(
    input: PlanConstraintInput,
    days: Int,
    onChange: (PlanConstraintInput) -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    // Never hide a constraint while it is applied, including after a navigation round trip.
    val visible = expanded || input != PlanConstraintInput()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    TextButton(onClick = {
        focus.clearFocus()
        keyboard?.hide()
        if (visible) onChange(PlanConstraintInput())
        expanded = !visible
    }) {
        Text(stringResource(if (visible) R.string.planner_clear_limits else R.string.planner_set_limits))
    }
    if (!visible) return
    Text(stringResource(R.string.planner_confirmed_limits), style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(
        value = input.duration,
        onValueChange = { onChange(input.copy(duration = it)) },
        label = { Text(stringResource(R.string.planner_duration)) },
        isError = !input.durationValid(days),
        supportingText = {
            if (!input.durationValid(days)) Text(stringResource(R.string.planner_duration_error, days * 24))
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth().testTag("PlannerDuration")
    )
    OutlinedTextField(
        value = input.wind,
        onValueChange = { onChange(input.copy(wind = it)) },
        label = { Text(stringResource(R.string.planner_wind)) },
        isError = !input.windValid(),
        supportingText = { if (!input.windValid()) Text(stringResource(R.string.planner_wind_error)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth().testTag("PlannerWind")
    )
    OutlinedTextField(
        value = input.feelsAbove,
        onValueChange = { onChange(input.copy(feelsAbove = it)) },
        label = { Text(stringResource(R.string.planner_feels_above)) },
        isError = !input.temperatureValid(),
        supportingText = { if (!input.temperatureValid()) Text(stringResource(R.string.planner_temperature_error)) },
        singleLine = true,
        // A decimal-only IME can omit the minus sign.
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = {
            focus.clearFocus()
            keyboard?.hide()
        }),
        modifier = Modifier.fillMaxWidth().testTag("PlannerFeels")
    )
    Text(stringResource(R.string.planner_zone, java.time.ZoneId.systemDefault().id), style = MaterialTheme.typography.bodySmall)
    TimeBound(R.string.planner_from, input.from) { onChange(input.copy(from = it)) }
    TimeBound(R.string.planner_until, input.until, input.from) { onChange(input.copy(until = it)) }
    if (!input.rangeValid()) {
        Text(stringResource(R.string.planner_range_error), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun TimeBound(label: Int, iso: String?, initial: String? = null, select: (String?) -> Unit) {
    val context = LocalContext.current
    val current = iso?.let { LocalDateTime.parse(it) }
    val start = current ?: initial?.let { LocalDateTime.parse(it).plusHours(1) }
        ?: LocalDateTime.now().plusHours(1).withMinute(0)
    val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
    val title = stringResource(label)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        TextButton(modifier = Modifier.weight(1f), onClick = {
            DatePickerDialog(context, { _, year, month, day ->
                TimePickerDialog(context, { _, hour, minute ->
                    select(LocalDateTime.of(year, month + 1, day, hour, minute).toString())
                }, start.hour, start.minute, DateFormat.is24HourFormat(context)).show()
            }, start.year, start.monthValue - 1, start.dayOfMonth).show()
        }) {
            Text(if (current == null) title else "$title · ${current.format(formatter)}")
        }
        if (current != null) {
            TextButton(onClick = { select(null) }) { Text(stringResource(R.string.planner_clear_bound)) }
        }
    }
}

@Composable
fun RecommendationsWarning(forecastDays: Int, useSaved: Boolean = false) {
    Column(
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
        ) {
            val infoIcon = Icons.Filled.Info
            Icon(imageVector = infoIcon,
                tint = MaterialTheme.colorScheme.outline,
                modifier = Modifier.size(15.dp),
                contentDescription = infoIcon.name)
            Text(text = stringResource(if (useSaved) R.string.planner_saved_basis else R.string.based_on_forecast, forecastDays),
                style = TextStyle(
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(0.5f)
                ))
        }
        WeatherSource()
    }
}

@Composable
fun WeatherSource() {
    val context = LocalContext.current
    val url = stringResource(id = R.string.open_meteo_link)
    TextButton(onClick = { openLinkInBrowser(context = context, url = url) }) {
        Text(text = stringResource(id = R.string.source),
            style = TextStyle(
                color = MaterialTheme.colorScheme.onBackground.copy(0.5f),
                textDecoration = TextDecoration.Underline))
    }
}

@Preview
@Composable
fun PlanYourActivityComposablePreview() {
    WeatherSyncTheme(darkTheme = true) {
        Surface {
            PlanYourActivityComposable(
                textFieldState = TextFieldState(
                    value = "Some",
                    error = UIText.Empty
                    //error = UIText.DynamicString("Text cannot be empty. ".repeat(4))
                ),
                isInProgress = false,
                refreshing = true,
                output = "Recommended times".repeat(30),
                forecastDays = 12,
                onIntent = {}
            )
        }
    }
}
