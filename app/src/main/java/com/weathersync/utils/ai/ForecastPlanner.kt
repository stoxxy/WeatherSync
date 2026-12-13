package com.weathersync.utils.ai

import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.features.activityPlanning.data.ForecastValue
import com.weathersync.features.activityPlanning.data.SingleForecast
import com.weathersync.features.activityPlanning.domain.PlanAnswer
import com.weathersync.features.activityPlanning.domain.PlanProgress
import com.weathersync.features.activityPlanning.domain.PlanProgressObserver
import com.weathersync.features.activityPlanning.domain.PlanConstraints
import com.weathersync.features.activityPlanning.local.LocalPlannerStore
import com.weathersync.utils.weather.weatherCodeToDescription
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

internal class InvalidPlannerActivity : IllegalArgumentException()
internal class ConfirmPlanDuration : IllegalArgumentException()
internal class NoForecastWindow : IllegalArgumentException()
internal class ForecastTooDetailed : IllegalArgumentException()
internal class NoModelSuggestion : IllegalStateException()

internal data class PlanQuery(
    val starts: List<Int>,
    val instructions: String,
    val prompt: String,
    val pattern: String,
    val outputTokens: Int,
    val final: Boolean,
    val labels: Map<String, Int>,
    val fixedDuration: Int?
)

private fun ForecastValue.number() = (value as Number).toDouble().toString().removeSuffix(".0")

/** The index is always the index in the original forecast, including after a split.
 * A batch owns its starts and also sees every hour through the end of each window. */
internal class ForecastPlanner(
    private val request: String,
    forecast: Forecast,
    private val now: LocalDateTime,
    private val limits: PlanConstraints
) {
    private val rows = forecast.forecast
    private val times = rows.map { LocalDateTime.parse(it.time.value.toString()) }
    private val place = forecast.locality
    private val fixedHours = limits.durationHours ?: durationHours(request).takeIf { it > 1 }
    private val hours = fixedHours ?: 1
    private val valid = BooleanArray(rows.size) { i ->
        val row = rows[i]
        row.usable() && row.adviceWeather()?.let { weather ->
            limits.windBelowKmh?.let { weather.windKmh < it } ?: true
        } == true && row.visibilityMetres() != null
    }
    private val starts: List<Int>
    private val profiles: List<List<String>>

    init {
        require(request.isNotBlank())
        if (rows.isEmpty()) throw NoForecastWindow()
        // The API normalizes clocks before this step. Never bridge a missing or repeated hour.
        require(times.zipWithNext().all { (a,b) -> a < b })
        val unit = rows.first()
        require(rows.all { it.temp.unit == unit.temp.unit && it.windSpeed.unit == unit.windSpeed.unit &&
            it.visibility.unit == unit.visibility.unit && it.apparentTemp.unit == unit.temp.unit &&
            it.precipProb.unit == unit.precipProb.unit && it.pressure.unit == unit.pressure.unit })
        starts = requestedHours(request, now, times).filter { covered(it, hours) }
        if (starts.isEmpty()) throw NoForecastWindow()
        profiles = rows.mapIndexed { i, row ->
            if (!valid[i]) emptyList() else with(row) {
                val condition = startSkyCode?.let { weatherCodeToDescription(it) + " @start / " }.orEmpty() +
                    weatherCodeToDescription((weatherCode.value as Number).toInt()) +
                    if (conditionAtEnd) " @end" else ""
                listOf(temp.number(), apparentTemp.number(), windSpeed.number(), precipProb.number(),
                    condition, humidity.number(), visibility.number(), pressure.number())
            }
        }
    }

    private fun covered(id: Int, length: Int): Boolean =
        length in 1..(rows.size - id) && (0 until length).all {
            valid[id + it] && times[id + it] == times[id].plusHours(it.toLong())
        }

    // Only equal profiles are coalesced. The hour IDs keep their original order and
    // date. For a varying two-hour window, exchanging the two values changes the input.
    private fun includedHours(ids: List<Int>, length: Int): Set<Int> =
        ids.flatMapTo(sortedSetOf()) { it until it + length }

    private fun table(ids: List<Int>, length: Int): String {
        val included = includedHours(ids, length)
        val byProfile = included.groupBy { profiles[it] }
        val unit = rows.first()
        return buildString {
            append("IDs are hourly. ")
            for (day in included.groupBy { times[it].toLocalDate() }.values) {
                // Restart the mapping at every gap so offsets cannot cross a clock change.
                var previous = -2
                for (id in day) {
                    if (id != previous + 1 || times[previous].plusHours(1) != times[id]) {
                        append("ID $id=${times[id]}. ")
                    }
                    previous = id
                }
            }
            val columns = listOf("temp ${unit.temp.unit}", "feels ${unit.temp.unit}",
                "wind ${unit.windSpeed.unit}", "precip %", "condition", "humidity %",
                "visibility ${unit.visibility.unit}", "pressure ${unit.pressure.unit}")
            // Across many distinct profiles avoid paying for constant values in every
            // hourly row. No rounding, averaging, or selection by activity takes place.
            val first = byProfile.keys.first()
            val (fixed, variable) = columns.indices.partition { column ->
                byProfile.size >= 4 && byProfile.keys.all { it[column] == first[column] }
            }
            if (fixed.isNotEmpty()) {
                append("\nAll hours: ").append(fixed.joinToString(", ") { "${columns[it]}=${first[it]}" })
            }
            append("\nIDs: ").append(variable.joinToString(",") { columns[it] }).append('\n')
            if (variable.size == 1 && byProfile.size == included.size &&
                included.last() - included.first() + 1 == included.size) {
                // One value per successive ID. Keep ranges short enough for a reader
                // to reconstruct any start without depending on an implicit gap.
                val column = variable.single()
                included.chunked(8).forEach { group ->
                    append(ranges(group)).append(": ")
                    append(group.joinToString(",") { profiles[it][column] }).append('\n')
                }
            } else {
                for ((profile, occurrences) in byProfile) {
                    append(ranges(occurrences)).append(": ").append(variable.joinToString(",") { profile[it] }).append('\n')
                }
            }
            append("Allowed starts: ").append(ranges(ids))
            val daylight = ids.filter { times[it].hour in 7..20 }
            if (daylight.isNotEmpty() && daylight.size != ids.size) {
                append("\n07:00 to 20:00 start IDs: ").append(ranges(daylight))
            }
        }
    }

    private fun input(ids: List<Int>, length: Int): String = buildString {
        append("Now $now. Place: $place. Activity: $request\n")
        if (fixedHours != null || length > 1) append("Duration: $length h. ")
        else append("Infer whole hours from the activity, default 1. ")
        limits.windBelowKmh?.let { append("Wind strictly below $it km/h throughout. ") }
        append('\n').append(table(ids, length))
    }

    private fun query(ids: List<Int>, length: Int, final: Boolean): PlanQuery {
        val choices = ids.joinToString("|", "(", ")")
        val duration = if (fixedHours != null || length > 1) length.toString() else "[1-9][0-9]{0,2}"
        val entry = "$choices/$duration"
        val line = """$entry: [^\r\n0-9:!?.。！？؟।]+[.!?。！？؟।]"""
        // Tokens in a bare row number carry no weather information. Expose a
        // human-readable key for every eligible start without reordering or ranking.
        val labels = if (!final) emptyMap() else ids.associateBy { id ->
            // The on-device grammar can reject a token beginning with a space
            // inside a multi-word enum value. Keep the constrained key ASCII-only.
            val profile = profiles[id]
            val sky = profile[4].replace(labelSeparator, "_").trim('_')
            val temp = profile[0].replace('.', 'p') + rows[id].temp.unit.last()
            val clock = times[id].toLocalTime().format(keyTime)
            "${sky}_${temp}_${clock}_id$id"
        }
        val instructions = "Compare the weather profiles over the whole requested duration. Respect place and time. " +
            "For flexible outdoor plans prefer daytime (07:00 to 20:00) with no precipitation and the lowest precipitation probability unless requested otherwise. " +
            "Use only given IDs. " +
            if (final) "Return JSON choices. Select by condition, temperature, local HHmm and id. Give the best start and only equally suitable alternatives, three at most. Hours is duration, default 1. Reason: one sentence in the request language linking a weather condition to this activity. No numbers. Empty list if unrelated or unsuitable."
            else "Return just one ID/hours. INVALID for unrelated input, NONE if unsuitable."
        val pattern = if (final) "INVALID|NONE|$line(\\n$line){0,2}" else "INVALID|NONE|$entry"
        return PlanQuery(ids, instructions, input(ids, length), pattern, if (final) 192 else 12, final,
            labels, length.takeIf { fixedHours != null || it > 1 })
    }

    /** LiteRT 0.16 exposes counts after prefill. Estimate before calling it, reserving
     * room for the conversation template and answer. The engine is the final bound. */
    private fun fits(ids: List<Int>, length: Int): Boolean {
        val q = query(ids, length, true)
        val text = q.instructions + q.prompt
        var cost = 0
        var letters = 0
        for (c in text) {
            when {
                c in 'A'..'Z' || c in 'a'..'z' -> if (letters++ % 3 == 0) cost++
                else -> {
                    letters = 0
                    cost += when {
                        c == ' ' -> 0
                        c.code < 128 -> 1
                        c.isLetter() -> 1
                        c.code < 2048 -> 2
                        else -> 3
                    }
                }
            }
        }
        return cost + q.outputTokens + 112 <= LocalPlannerStore.MODEL_CONTEXT_TOKENS
    }

    // Find a fitting prefix. More than one call is needed only for a long input or
    // when the comparison benchmark explicitly forces small batches.
    private fun split(pool: List<Int>, length: Int, cap: Int): List<List<Int>> {
        val batches = mutableListOf<List<Int>>()
        var from = 0
        while (from < pool.size) {
            var hi = minOf(pool.size, from + cap)
            var lo = from
            if (fits(pool.subList(from, hi), length)) lo = hi
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (fits(pool.subList(from, mid), length)) lo = mid else hi = mid - 1
            }
            if (lo == from) throw ForecastTooDetailed()
            batches += pool.subList(from, lo)
            from = lo
        }
        return batches
    }

    fun batches(forceSmallBatches: Boolean = false): List<List<Int>> =
        split(starts, hours, if (forceSmallBatches) 12 else starts.size)

    private data class Choice(val id: Int, val length: Int, val reason: String)

    private fun read(raw: String, allowed: List<Int>, length: Int, final: Boolean): List<Choice> {
        if (raw.trim() == "NONE") return emptyList()
        val used = mutableSetOf<String>()
        val supplied = includedHours(allowed, length)
        var needsDuration = false
        val answers = raw.trim().lines().mapNotNull { line ->
            val pair = line.substringBefore(": ").split('/')
            if (pair.size != 2) return@mapNotNull null
            val id = pair[0].toIntOrNull() ?: return@mapNotNull null
            val count = pair[1].toIntOrNull() ?: return@mapNotNull null
            if (id !in allowed || ((fixedHours != null || length > 1) && count != length)) return@mapNotNull null
            if (!covered(id, count) || (id until id + count).any { it !in supplied }) {
                if (fixedHours == null && count > 1) needsDuration = true
                return@mapNotNull null
            }
            val reason = line.substringAfter(": ", "").trim()
            if (final) {
                if (!isCompletePlannerExplanation(reason, request) ||
                    !PlannerConditions(rows.subList(id, id + count)).supports(reason) ||
                    !used.add(normalizedExplanation(reason))) return@mapNotNull null
            }
            Choice(id, count, reason)
        }.distinctBy { it.id }
        if (needsDuration) throw ConfirmPlanDuration()
        if (answers.isEmpty() || answers.size > (if (final) 3 else 1)) throw NoModelSuggestion()
        return answers
    }

    suspend fun generate(
        initial: List<List<Int>>,
        use24h: Boolean,
        clock: () -> LocalDateTime,
        answer: suspend (PlanQuery) -> String
    ): PlanAnswer {
        val progress = currentCoroutineContext()[PlanProgressObserver]?.takeIf { initial.size > 1 }
        var batches = initial
        var length = hours
        while (batches.size > 1) {
            val finalists = mutableListOf<Choice>()
            for ((index, batch) in batches.withIndex()) {
                currentCoroutineContext().ensureActive()
                progress?.report?.invoke(PlanProgress(index + 1, batches.size))
                val raw = answer(query(batch, length, false))
                if (raw.trim() == "INVALID") throw InvalidPlannerActivity()
                finalists += read(raw, batch, length, false)
            }
            if (finalists.isEmpty()) throw NoModelSuggestion()
            val duration = finalists.map { it.length }.distinct().singleOrNull() ?: throw ConfirmPlanDuration()
            val next = split(finalists.map { it.id }, duration, finalists.size)
            if (next.size >= batches.size) throw ForecastTooDetailed()
            batches = next
            length = duration
        }
        currentCoroutineContext().ensureActive()
        progress?.report?.invoke(PlanProgress(1, 1))
        val ids = batches.single()
        val raw = answer(query(ids, length, true))
        if (raw.trim() == "INVALID") throw InvalidPlannerActivity()
        val current = clock()
        val accepted = read(raw, ids, length, true).filter { times[it.id] >= current }
        if (accepted.isEmpty()) throw NoModelSuggestion()
        if (accepted.map { it.length }.distinct().size > 1) throw ConfirmPlanDuration()
        val formatter = DateTimeFormatter.ofPattern(if (use24h) "yyyy-MM-dd HH:mm" else "yyyy-MM-dd hh:mm a")
        val text = accepted.joinToString("\n\n") { choice ->
            val start = times[choice.id]
            val end = if (choice.length == 1) "" else " – " + start.plusHours(choice.length.toLong()).format(formatter)
            val window = rows.subList(choice.id, choice.id + choice.length)
            fun span(field: (SingleForecast) -> ForecastValue): String {
                val data = window.map { (field(it).value as Number).toDouble() }
                val range = if (data.min() == data.max()) data.first().toString() else "${data.min()}–${data.max()}"
                return "$range ${field(window.first()).unit}".replace(" %", "%")
            }
            "${start.format(formatter)}$end · ${span { it.temp }} · ${span { it.windSpeed }} · ${span { it.precipProb }}\n${choice.reason}"
        }
        return PlanAnswer(text, accepted.minOf { times[it.id] })
    }
}

private val labelSeparator = Regex("[^A-Za-z0-9]+")
private val keyTime = DateTimeFormatter.ofPattern("HHmm", java.util.Locale.ROOT)

private fun ranges(values: List<Int>): String = buildList<String> {
    var i = 0
    while (i < values.size) {
        val first = values[i++]
        while (i < values.size && values[i] == values[i - 1] + 1) i++
        val last = values[i - 1]
        add(if (first == last) "$first" else "$first-$last")
    }
}.joinToString(",")
