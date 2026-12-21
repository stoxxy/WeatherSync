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
import com.weathersync.utils.weather.canonicalWindUnit
import java.math.BigDecimal
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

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
    val fixedDuration: Int?,
    val maxChoices: Int,
    val hasTimeline: Boolean,
    val conditions: Map<Int, String> = emptyMap(),
    val events: Map<String, EventReference> = emptyMap(),
    val classifyDuration: Boolean = false
) {
    fun schema() = planSchema(labels, fixedDuration, maxChoices, classifyDuration)
    fun parse(json: String) = planLines(json, labels, events, classifyDuration)
}

private fun ForecastValue.number() = (value as Number).toDouble().toString().removeSuffix(".0")

// Do strict comparisons in decimal units. For example, 3.3 m/s is exactly
// 11.88 km/h, while binary multiplication may produce 11.879999999999999.
private fun SingleForecast.withinLimits(limits: PlanConstraints): Boolean {
    val windBound = limits.windBelowKmh
    if (windBound != null) {
        val speed = BigDecimal.valueOf((windSpeed.value as Number).toDouble())
        val kmh = when (canonicalWindUnit(windSpeed.unit)) {
            "km/h" -> speed
            "m/s" -> speed * BigDecimal("3.6")
            "mi/h" -> speed * BigDecimal("1.609344")
            else -> return false
        }
        if (kmh >= BigDecimal.valueOf(windBound)) return false
    }
    val lower = limits.feelsAboveC ?: return true
    val value = BigDecimal.valueOf((apparentTemp.value as Number).toDouble())
    val celsius = BigDecimal.valueOf(lower)
    return when (apparentTemp.unit) {
        "°C" -> value > celsius
        "°F" -> value > celsius * BigDecimal("1.8") + BigDecimal("32")
        else -> false
    }
}

/** The index is always the index in the original forecast, including after a split.
 * A batch owns its starts and also sees every hour through the end of each window. */
internal class ForecastPlanner(
    private val request: String,
    private val forecast: Forecast,
    private val now: LocalDateTime,
    private val limits: PlanConstraints,
    private val language: String = Locale.getDefault().toLanguageTag(),
    private val startDay: LocalDate? = null
) {
    // When the app and instructions have the same language, preserve the
    // request language. For translated output name the locale explicitly.
    private val outputLanguage = Locale.forLanguageTag(language).let { locale ->
        val name = locale.getDisplayLanguage(Locale.ENGLISH)
        val native = locale.getDisplayLanguage(locale)
        if (native.isBlank() || native == name) "the request language" else "$name ($native)"
    }
    private val rows = forecast.forecast
    private val times = rows.map { LocalDateTime.parse(it.time.value.toString()) }
    private val place = forecast.locality
    private val fixedHours = limits.durationHours
    private val hours = fixedHours ?: 1
    private val observed = BooleanArray(rows.size) { i ->
        val row = rows[i]
        row.usable() && row.visibilityMetres()?.isFinite() == true &&
            row.temp.unit in setOf("°C", "°F") &&
            canonicalWindUnit(row.windSpeed.unit) in setOf("km/h", "m/s", "mi/h")
    }
    private val valid = BooleanArray(rows.size) { observed[it] && rows[it].withinLimits(limits) }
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
        // An expression in prose can refer to a time to avoid, a deadline or a duration.
        // Never exclude rows based on language-specific guesses about the request.
        starts = times.indices.filter { (startDay == null || times[it].toLocalDate() == startDay) && covered(it, hours) }
        if (starts.isEmpty()) throw NoForecastWindow()
        profiles = rows.mapIndexed { i, row ->
            if (!observed[i]) emptyList() else with(row) {
                val condition = startSkyCode?.let { weatherCodeToDescription(it) + " @start / " }.orEmpty() +
                    weatherCodeToDescription((weatherCode.value as Number).toInt()) +
                    if (conditionAtEnd) " @end" else ""
                listOf(temp.number(), apparentTemp.number(), windSpeed.number(), precipProb.number(),
                    condition, humidity.number(), visibility.number(), pressure.number())
            }
        }
    }

    private fun covered(id: Int, length: Int): Boolean =
        length in 1..(rows.size - id) && times[id] >= now &&
            (limits.startFrom == null || times[id] >= limits.startFrom) &&
            (limits.finishBy == null || times[id].plusHours(length.toLong()) <= limits.finishBy) &&
            (0 until length).all {
                valid[id + it] && times[id + it] == times[id].plusHours(it.toLong())
            }

    // Only equal profiles are coalesced. The hour IDs keep their original order and
    // date. For a varying two-hour window, exchanging the two values changes the input.
    private fun includedHours(ids: List<Int>, length: Int): Set<Int> =
        ids.flatMapTo(sortedSetOf()) { it until it + length }

    // A window can end at a deadline or at the boundary of a ranking group.
    // Show an adjacent change on the timeline even when that hour is not a
    // selectable start. Never fill gaps intentionally left by a sparse trial.
    private fun eventHours(ids: List<Int>, length: Int, grouped: Boolean): Set<Int> {
        val included = includedHours(ids, length)
        val context = included.toSortedSet()
        for (i in included) {
            for (step in listOf(-1, 1)) {
                val at = i + step
                if (at in included || at !in rows.indices || !observed[at]) continue
                if (!grouped && at in starts) continue
                if (times[at] >= now && times[at] == times[i].plusHours(step.toLong()) &&
                    profiles[i][4] != profiles[at][4]) context += at
            }
        }
        return context
    }

    // When a condition recurs, its compact row can straddle another event. Show
    // short event sequences in time order as well. Never bridge omitted hours.
    private fun timeline(included: Set<Int>): String {
        if (included.none { profiles[it][4] != profiles[included.first()][4] }) return ""
        val runs = mutableListOf<IntRange>()
        for (id in included) {
            val last = runs.lastOrNull()
            if (last != null && id == last.last + 1 && times[last.last].plusHours(1) == times[id] &&
                profiles[id][4] == profiles[last.last][4]) {
                runs[runs.lastIndex] = last.first..id
            } else {
                if (runs.size == 6) return "" // Keep the full ID table for more complex sequences.
                runs += id..id
            }
        }
        // Clock-only keys are unambiguous only inside one calendar day.
        if (times[included.first()].toLocalDate() != times[included.last()].plusHours(1).toLocalDate()) return ""
        fun time(t: LocalDateTime) = t.toLocalTime().toString()
        return runs.joinToString(", ", prefix = "\nTimeline: ") {
            "${time(times[it.first])}-${time(times[it.last].plusHours(1))} ${profiles[it.first][4]}"
        }
    }

    private fun daytime(id: Int) = times[id].hour in 7..20

    /** Describe the measured range in each time band. No absolute thresholds,
     * activity names or preferred conditions enter this transformation. Even
     * the extrema remain equally selectable, e.g. for precipitation photography. */
    private fun periodKeys(ids: List<Int>): Map<Int, String> {
        val keys = mutableMapOf<Int, String>()
        for ((day, group) in ids.groupBy(::daytime)) {
            val period = if (day) "Daytime" else "Nighttime"
            val chances = group.associateWith { profiles[it][3].toDouble() }
            val min = chances.values.min()
            val max = chances.values.max()
            for ((id, value) in chances) {
                val relative = when {
                    min == max -> ""
                    value == min -> "lowest_"
                    value == max -> "highest_"
                    else -> "intermediate_"
                }
                val profile = profiles[id]
                val chance = profile[3].replace('.', 'p')
                val sky = profile[4].replace(labelSeparator, "_").trim('_')
                val temp = profile[0].replace('.', 'p') + rows[id].temp.unit.last()
                keys[id] = "${period}_${relative}${chance}pct_${sky}_$temp"
            }
        }
        return keys
    }

    private fun table(ids: List<Int>, length: Int, describeProfiles: Boolean, keys: Map<Int, String>): String {
        val periodFirst = keys.isNotEmpty()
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
                        append("ID $id=${times[id]} ${times[id].dayOfWeek.name.take(3)}. ")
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
            // With a few recurring profiles the row-index lists can dwarf the
            // weather values. Keep each measurement adjacent to its meaning.
            if (periodFirst || (describeProfiles && byProfile.size in 2..3 && included.size > byProfile.size)) {
                for ((profile, occurrences) in byProfile) {
                    append("\n").append(profile[4]).append(": ")
                    append(profile[3]).append("% precipitation chance, ")
                    append(profile[0]).append(unit.temp.unit).append(", feels ").append(profile[1]).append(unit.temp.unit)
                    append(", wind ").append(profile[2]).append(" ").append(unit.windSpeed.unit)
                    append(", humidity ").append(profile[5]).append("%, visibility ").append(profile[6]).append(unit.visibility.unit)
                    append(", pressure ").append(profile[7]).append(unit.pressure.unit)
                    if (periodFirst) {
                        // Show the exact legal key prefixes beside the measurements.
                        // Both periods are available. No condition is ranked here.
                        for ((prefix, group) in occurrences.groupBy { keys.getValue(it) }) {
                            append("\n  ").append(prefix).append(" IDs ").append(ranges(group))
                        }
                    } else append(". IDs ").append(ranges(occurrences))
                }
                append("\n")
            } else {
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
            }
            append("Allowed starts: ").append(ranges(ids))
            val daytimeIds = ids.filter(::daytime)
            if (!periodFirst && daytimeIds.isNotEmpty() && daytimeIds.size != ids.size) {
                append("\n07:00 to 20:00 start IDs: ").append(ranges(daytimeIds))
            }
        }
    }

    private fun input(ids: List<Int>, length: Int, events: String, compact: Boolean, keys: Map<Int, String>, inferHours: Boolean): String = buildString {
        append("Now $now. Place: $place. ")
        if (compact) append("Activity: $request\n")
        if (fixedHours != null || length > 1) append("Duration: $length h. ")
        else if (inferHours) append("Infer whole hours from the activity, default 1. ")
        else append("Compare hourly starts. ")
        limits.windBelowKmh?.let { append("Wind strictly below $it km/h throughout. ") }
        limits.feelsAboveC?.let { append("Feels strictly above $it °C throughout. ") }
        append('\n').append(table(ids, length, describeProfiles = !compact && events.isEmpty(), keys = keys))
        if (events.isNotEmpty()) {
            append(events)
            if (startDay == null) append("\nStart times: ").append(ids.joinToString(", ") { times[it].toLocalTime().toString() })
        }
        if (startDay != null) {
            // A date makes the local start clock unambiguous. Expose it next
            // to the row rather than asking the model to add an offset.
            append("\nStart times (HHmm=ID): ")
            append(ids.joinToString(", ") { "${times[it].format(keyTime)}=$it" })
        }
        if (!compact) append("\nRequest: ").append(request)
    }

    private fun query(
        ids: List<Int>, length: Int, final: Boolean, events: String = "", context: Set<Int> = emptySet(),
        classifyDuration: Boolean = false
    ): PlanQuery {
        // Preserve the weather name in intermediate comparisons as well. A
        // standalone digit previously carried no information about its row.
        val varied = !final && ids.any { profiles[it][4] != profiles[ids.first()][4] }
        val candidates = ids.associateBy { id ->
            when {
                startDay != null -> times[id].format(keyTime)
                varied -> profiles[id][4].replace(labelSeparator, "_").trim('_') + "_id$id"
                else -> id.toString()
            }
        }
        val choices = candidates.keys.joinToString("|", "(", ")")
        val duration = if (fixedHours != null || length > 1) length.toString() else "[1-9][0-9]{0,2}"
        val entry = "$choices/$duration"
        val relation = if (events.isEmpty()) "" else "(/(before|after)@[0-9]+)?"
        val line = """$entry$relation: [^\r\n0-9:!?.。！？؟।]+[.!?。！？؟।]"""
        val conditions = if (events.isEmpty()) emptyMap() else
            context.associateWith { profiles[it][4].replace(labelSeparator, "_").trim('_') }
        val labels = linkedMapOf<String, Int>()
        if (!final) labels.putAll(candidates)
        // Beyond the short forecast horizon use a compact table with the goal
        // before the long date index. Only the presentation changes, never the rows.
        val compact = events.isEmpty() && ids.size > 2 * 24
        val mixedTimes = ids.any(::daytime) && !ids.all(::daytime)
        // When weather alone cannot distinguish the two time bands, present
        // the time band as the first choice in the same constrained response.
        // Multi-hour starts need the full sequence instead of one profile.
        val periodFirst = final && startDay == null && length == 1 && !compact && events.isEmpty() && mixedTimes &&
            ids.groupBy { profiles[it] }.let { groups ->
                groups.size <= 3 && groups.values.any { it.any(::daytime) && !it.all(::daytime) }
            }
        val keys = if (periodFirst) periodKeys(ids) else emptyMap()
        val references = mutableMapOf<String, EventReference>()
        if (final) for (id in ids) {
            val clock = times[id].toLocalTime().format(keyTime)
            val profile = profiles[id]
            val sky = profile[4].replace(labelSeparator, "_").trim('_')
            if (events.isNotEmpty()) {
                // Bound the grammar by the number of weather transitions on the
                // timeline. Never rank conditions, or infer the user's intended event.
                val within = (id until id + length).map { conditions.getValue(it) }.toSet()
                // For an already resolved date, let the model select the
                // clock first, then only relations supported at that clock.
                fun eventKey(condition: String, relation: String) = if (startDay == null)
                    "${condition}_${relation}_$clock" else "${clock}_${relation}_$condition"
                for (condition in within) labels[eventKey(condition, "during")] = id
                for (direction in listOf(1, -1)) {
                    var at = if (direction == 1) id + length else id - 1
                    val relationName = if (direction == 1) "before" else "after"
                    while (at in conditions && times[at] == times[id].plusHours((at - id).toLong())) {
                        val condition = conditions.getValue(at)
                        if (condition !in within) {
                            val key = eventKey(condition, relationName)
                            if (key !in labels) {
                                labels[key] = id
                                references[key] = EventReference(relationName, at)
                            }
                        }
                        at += direction
                    }
                }
            } else if (startDay != null) {
                labels[clock] = id
            } else if (periodFirst) {
                labels["${keys.getValue(id)}_${clock}_id$id"] = id
            } else {
                // Emit the observed condition first. Its continuation in the JSON grammar
                // contains only times at which that condition actually occurs.
                val temp = profile[0].replace('.', 'p') + rows[id].temp.unit.last()
                val chance = profile[3].replace('.', 'p')
                // Let the model select a broad clock range before decoding a
                // four-digit time. The bands are civil hours, not sunrise estimates.
                val band = when {
                    !mixedTimes -> ""
                    daytime(id) -> "daytime_"
                    else -> "nighttime_"
                }
                labels["${sky}_P${chance}_${temp}_$band${clock}_id$id"] = id
            }
        }
        val goal = "Compare complete windows. Respect the request, place and time. " +
            "For flexible outdoor plans prefer 07:00 to 20:00 with the lowest precipitation risk unless requested otherwise. "
        // Unconstrained groups compared one-hour starts. The final model only
        // needs to distinguish an explicit longer request, never invent a count
        // from the IDs of the finalists.
        val durationHint = if (classifyDuration)
            "First read the user's request alone. Set requested_duration to unspecified if absent, " +
                "one_hour for one hour, multiple_hours for longer than one hour. " +
                "For multiple_hours leave choices empty."
        else "Hours is duration."
        val clockGoal = "Choose a plausible local start time for the activity. " +
            "Consider the purpose and usual timing of the activity, any stated time preferences and the weather. " +
            "Prefer daytime unless the request suggests otherwise. "
        val instructions = when {
            !final && startDay != null -> clockGoal + "Return one listed HHmm start."
            !final -> goal + "Allow typos and informal wording. Nominate the closest match in this group. " +
                if (varied) "Return one condition_id." else "Return one ID."
            startDay != null -> clockGoal +
                "Select one listed HHmm. Use the weather during that time unless the user asks for a time before or after an event. " +
                "Hours is duration. In one sentence in $outputLanguage explain how a specific forecast condition " +
                "helps the activity. Omit numbers and times. Empty choices if unsuitable."
            events.isNotEmpty() ->
                "Match the requested weather first. Select one start: event_during_HHmm for that weather, " +
                "event_before_HHmm to finish before it starts, event_after_HHmm to start after it ends. " +
                "$durationHint Write one sentence in $outputLanguage explaining how this fits the request. " +
                "Omit intensity, times and numbers. Empty choices if unsuitable."
            periodFirst ->
                "Choose one start key. Percentages are the risk of precipitation, not suitability scores. " +
                "Use these prefixes for ordinary outdoor activities: Daytime_lowest by default, " +
                "Nighttime_lowest if requested at night. If all risks are equal, use the period alone. " +
                "Requested weather takes priority. To observe precipitation, use Daytime_highest or Nighttime_highest when it matches the forecast. " +
                "$durationHint Explain one benefit in $outputLanguage, without numbers or times. Empty choices if unsuitable."
            compact -> goal + "Start with the matching sky condition, P (precipitation %), temperature, HHmm, id. " +
                "$durationHint Explain how the selected weather helps in one sentence in $outputLanguage. " +
                "Preserve uncertainty. Omit amounts, times and numbers. Empty choices if unsuitable."
            else -> "Match the requested weather. Otherwise choose a daytime start (07:00 to 20:00) with minimum precipitation chance. " +
                "Compare all hours of the activity. $durationHint In one sentence in $outputLanguage name a specific " +
                "forecast factor and its practical benefit. Omit numbers and times. Empty choices if unsuitable."
        }
        val pattern = if (final) "NONE|$line" else choices
        val budget = when {
            !final && startDay != null -> 12
            varied -> 48
            !final -> 12
            events.isEmpty() -> 112
            else -> 136
        }
        return PlanQuery(ids, instructions, input(ids, length, events, compact, keys, final && !classifyDuration), pattern, budget, final,
            labels, length.takeIf { fixedHours != null || it > 1 }, 1, events.isNotEmpty(), conditions, references, classifyDuration)
    }

    /** LiteRT 0.16 exposes counts after prefill. Estimate before calling it, reserving
     * room for the conversation template and answer. The engine is the final bound. */
    private fun fits(q: PlanQuery) = fits(q.instructions + q.prompt, q.outputTokens)

    private fun fits(text: String, outputTokens: Int): Boolean {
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
        return cost + outputTokens + 112 <= LocalPlannerStore.MODEL_CONTEXT_TOKENS
    }

    // One ranked result keeps the explanation and its evidence in one context.
    // The optional timeline cannot force an extra call or remove a start.
    private fun finalQuery(ids: List<Int>, length: Int, grouped: Boolean = false): PlanQuery? {
        val classifyDuration = grouped && fixedHours == null && length == 1
        val compact = query(ids, length, true, classifyDuration = classifyDuration).takeIf(::fits) ?: return null
        val context = eventHours(ids, length, grouped)
        val events = timeline(context)
        if (events.isEmpty()) return compact
        return query(ids, length, true, events, context, classifyDuration).takeIf(::fits) ?: compact
    }

    // Find a fitting prefix. More than one call is needed only for a long input or
    // when the comparison benchmark explicitly forces small batches.
    private fun split(pool: List<Int>, length: Int, cap: Int, grouped: Boolean = false): List<List<Int>> {
        val batches = mutableListOf<List<Int>>()
        var from = 0
        while (from < pool.size) {
            var hi = minOf(pool.size, from + cap)
            var lo = from
            if (finalQuery(pool.subList(from, hi), length, grouped) != null) lo = hi
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (finalQuery(pool.subList(from, mid), length, grouped) != null) lo = mid else hi = mid - 1
            }
            if (lo == from) throw ForecastTooDetailed()
            batches += pool.subList(from, lo)
            from = lo
        }
        // A round of singletons cannot compare any two starts. Ask for a narrower
        // range before loading the model rather than calling it once per start.
        if (batches.size > 1 && batches.size == pool.size) throw ForecastTooDetailed()
        return batches
    }

    /** Bind the requested start date before any group can eliminate its hours.
     * Keep source IDs and the entire forecast for windows crossing midnight. */
    suspend fun forRequest(resolveDay: suspend (CalendarQuery) -> String): ForecastPlanner {
        // Consult the original horizon. Missing rows might leave a single usable
        // date even though the user asked for a different day.
        if (forecast.forecastDays == 1 || startDay != null) return this
        // Use the remaining local interval starts, before weather and form filters.
        // A blocked day must still be recognisable so we can report no matching window.
        val forecastDates = times.indices.filter { observed[it] && times[it] >= now }
            .mapTo(linkedSetOf()) { times[it].toLocalDate() }
        val calendar = CalendarQuery(now.toLocalDate(), forecastDates, request, inferDuration = fixedHours == null)
        if (!fits(calendar.instructions + calendar.prompt, calendar.outputTokens)) throw ForecastTooDetailed()
        val day = calendar.startDate(resolveDay(calendar)) ?: return this
        currentCoroutineContext().ensureActive()
        // The dated response already resolved the duration. Never ask the
        // weather comparison to infer it again from alternative clock times.
        val resolved = if (fixedHours == null) limits.copy(durationHours = 1) else limits
        return ForecastPlanner(request, forecast, now, resolved, language, day)
    }

    fun batches(forceSmallBatches: Boolean = false): List<List<Int>> =
        split(starts, hours, if (forceSmallBatches) 12 else starts.size)

    private data class Choice(val id: Int, val length: Int, val reason: String)

    private fun readFinal(raw: String, query: PlanQuery, length: Int): List<Choice> {
        if (raw.trim() == "NONE") return emptyList()
        val allowed = query.starts
        val used = mutableSetOf<String>()
        val supplied = includedHours(allowed, length)
        var needsDuration = false
        val answers = raw.trim().lines().mapNotNull { line ->
            val pair = line.substringBefore(": ").split('/')
            if (pair.size != 2 && !(query.hasTimeline && pair.size == 3)) return@mapNotNull null
            val id = pair[0].toIntOrNull() ?: return@mapNotNull null
            val count = pair[1].toIntOrNull() ?: return@mapNotNull null
            if (id !in allowed || ((fixedHours != null || length > 1) && count != length)) return@mapNotNull null
            if (!covered(id, count) || (id until id + count).any { it !in supplied }) {
                if (fixedHours == null && count > 1) needsDuration = true
                return@mapNotNull null
            }
            val reason = line.substringAfter(": ", "").trim()
            // The model cites an event. Verify that every intervening hour
            // was shown and that there is no discontinuity in local time.
            if (pair.size == 3) {
                val event = pair[2].substringAfter('@', "").toIntOrNull() ?: return@mapNotNull null
                val path = when (pair[2].substringBefore('@')) {
                    "before" -> if (event >= id + count) (id + count)..event else return@mapNotNull null
                    "after" -> if (event < id) event until id else return@mapNotNull null
                    else -> return@mapNotNull null
                }
                if (event !in query.conditions || path.any {
                        it !in query.conditions || times[it] != times[id].plusHours((it - id).toLong())
                    }) return@mapNotNull null
            }
            if (!isCompletePlannerExplanation(reason, request) ||
                !used.add(normalizedExplanation(reason))) return@mapNotNull null
            Choice(id, count, reason)
        }.distinctBy { it.id }
        if (needsDuration) throw ConfirmPlanDuration()
        if (answers.isEmpty() || answers.size > query.maxChoices) throw NoModelSuggestion()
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
        val length = hours
        while (batches.size > 1) {
            val finalists = mutableListOf<Int>()
            for ((index, batch) in batches.withIndex()) {
                currentCoroutineContext().ensureActive()
                progress?.report?.invoke(PlanProgress(index + 1, batches.size))
                val context = eventHours(batch, length, grouped = true)
                val events = timeline(context)
                val selection = if (events.isEmpty()) query(batch, length, false) else
                    query(batch, length, false, events, context).takeIf(::fits) ?: query(batch, length, false)
                // A group sees only part of the forecast. Its only authority is to
                // nominate one of its own starts. A missing or unrecognised key
                // cannot reject the request or discard another group's choice.
                val key = answer(selection).trim()
                val id = selection.labels[key] ?: continue
                if (covered(id, length)) finalists += id
            }
            if (finalists.isEmpty()) throw NoModelSuggestion()
            val next = split(finalists, length, finalists.size, grouped = true)
            if (next.size >= batches.size) throw ForecastTooDetailed()
            batches = next
        }
        currentCoroutineContext().ensureActive()
        progress?.report?.invoke(PlanProgress(1, 1))
        val ids = batches.single()
        val comparison = finalQuery(ids, length, grouped = initial.size > 1) ?: throw ForecastTooDetailed()
        val raw = answer(comparison)
        val current = clock()
        val accepted = readFinal(raw, comparison, length).filter { times[it.id] >= current }
        if (accepted.isEmpty()) throw NoModelSuggestion()
        // With no explicit duration the groups only compared one-hour windows.
        // Do not present an inferred longer interval until it can be checked in full.
        if (initial.size > 1 && fixedHours == null && accepted.any { it.length > 1 }) throw ConfirmPlanDuration()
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
        return PlanAnswer(text, accepted.minOf { times[it.id] }, accepted.map { it.id })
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
