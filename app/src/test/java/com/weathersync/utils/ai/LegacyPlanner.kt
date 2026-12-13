package com.weathersync.utils.ai

import com.weathersync.features.activityPlanning.data.SingleForecast
import java.time.LocalDateTime
import kotlin.math.abs

// Reference behavior at d5ccc57. Retained only to reproduce the loss of windows
// and per-window repair costs in the thesis. Never linked into the app.
/** Spread rows across days, rare conditions and the largest remaining chronological gaps. */
internal fun compactHours(ids: List<Int>, times: List<LocalDateTime>, rows: List<SingleForecast>, budget: Int = 12): List<Int> {
    require(budget > 0)
    if (ids.size <= budget) return ids
    val selected = linkedSetOf<Int>()
    val byCondition = ids.groupBy { rows[it].weatherCode.value }.values.sortedBy { it.size }
    val byDay = ids.groupBy { times[it].toLocalDate() }.values
    fun add(index: Int) { if (selected.size < budget) selected.add(index) }
    // Reserve room for every day before filling the remaining slots with rare conditions.
    // One representative of the rarest condition still belongs to one of the covered days.
    byCondition.take((budget - byDay.size + 1).coerceAtLeast(1)).forEach { add(it[it.size / 2]) }
    byDay.forEach { day ->
        if (day.none(selected::contains)) add(day[day.size / 2])
    }
    byCondition.forEach { group ->
        if (group.none(selected::contains)) add(group[group.size / 2])
    }
    // Preserve isolated numerical extrema even if the provider keeps the same WMO code.
    fun number(value: Any) = (value as? Number)?.toDouble()
    val factors: List<(SingleForecast) -> Double> = listOf(
        { number(it.windSpeed.value)!! }, { number(it.precipProb.value)!! },
        { number(it.temp.value)!! }, { number(it.visibility.value)!! }
    )
    for (factor in factors) {
        val groups = ids.groupBy { factor(rows[it]) }.toSortedMap()
        if (groups.size > 1) {
            for (extreme in listOf(groups.getValue(groups.firstKey()), groups.getValue(groups.lastKey()))) {
                if (extreme.size == 1) add(extreme.single())
            }
        }
    }
    while (selected.size < budget) {
        add(ids.maxBy { id -> selected.minOf { abs(it - id) } })
    }
    return selected.sorted()
}

internal data class ExplainedHour(val id: Int, val reason: String)

internal suspend fun explainSelectedForecastHours(
    selected: List<Int>,
    activity: String,
    supported: (id: Int, reason: String) -> Boolean = { _, _ -> true },
    explain: suspend (id: Int, repairing: Boolean) -> String
): List<ExplainedHour> {
    val used = mutableSetOf<String>()
    var repaired = false
    val accepted = selected.distinct().mapNotNull { id ->
        fun valid(text: String) = isCompletePlannerExplanation(text, activity) &&
            normalizedExplanation(text) !in used && supported(id, text)

        var reason = explain(id, false).trim()
        if (!valid(reason)) {
            if (repaired) return@mapNotNull null
            repaired = true
            reason = explain(id, true).trim()
            if (!valid(reason)) return@mapNotNull null
        }
        used += normalizedExplanation(reason)
        ExplainedHour(id, reason)
    }
    require(accepted.isNotEmpty()) { "No complete, supported planner explanation after repair" }
    return accepted
}
