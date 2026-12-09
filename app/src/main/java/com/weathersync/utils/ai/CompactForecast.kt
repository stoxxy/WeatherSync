package com.weathersync.utils.ai

import com.weathersync.features.activityPlanning.data.SingleForecast
import java.time.LocalDateTime
import kotlin.math.abs

private fun number(value: Any) = (value as? Number)?.toDouble()
internal fun SingleForecast.usable(): Boolean {
    val amounts = listOf(temp, windSpeed, precipProb, humidity, visibility, apparentTemp, pressure)
    if (!amounts.all { number(it.value)?.isFinite() == true }) return false
    return number(precipProb.value)!! in 0.0..100.0 && number(humidity.value)!! in 0.0..100.0 &&
        number(windSpeed.value)!! >= 0 && number(visibility.value)!! >= 0 &&
        number(weatherCode.value)?.toInt() in setOf(0,1,2,3,45,48,51,53,55,56,57,61,63,65,66,67,71,73,75,77,80,81,82,85,86,95,96,99)
}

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

internal fun parseExplainedHours(text: String, allowed: List<Int>): List<ExplainedHour> {
    val lines = text.trim().lines()
    require(lines.size in 1..3)
    val items = lines.map { line ->
        val parts = line.split('|', limit = 2)
        require(parts.size == 2 && parts[1].isNotBlank())
        val id = parts[0].trim().toInt()
        require(id in allowed)
        ExplainedHour(id, parts[1].trim())
    }
    require(items.distinctBy { it.id }.size == items.size)
    return items
}
