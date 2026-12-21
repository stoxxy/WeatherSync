package com.weathersync

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ResponseFormat
import com.weathersync.features.activityPlanning.local.LocalPlannerStore
import com.weathersync.utils.ai.CalendarQuery
import com.weathersync.utils.ai.LocalWeatherAI
import com.weathersync.utils.ai.NoForecastWindow
import com.weathersync.utils.ai.NoModelSuggestion
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** Paired day-only evaluation. Both variants use the same engine, fresh conversations and a fixed duration. */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalApi::class)
class CalendarComparisonTest {
    @Test fun compareDaysOnCpu() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("calendarStudy") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun readCases(file: String) = instrumentation.context.assets.open(file).bufferedReader().useLines { lines ->
            lines.map { it.split('\t') }.toList().also { rows ->
                check(rows.size == 30 && rows.all { it.size == 7 } && rows.distinctBy { it.first() }.size == rows.size)
            }
        }
        // Score the unseen set first. Replay earlier development inputs separately
        // without repeating their reference run or pooling the two measurements.
        val evaluation = readCases("calendar-evaluation.tsv")
        val development = readCases("calendar-cases.tsv")
        val store = LocalPlannerStore(instrumentation.targetContext)
        val ai = LocalWeatherAI(store)
        runBlocking {
            store.withTextEngine { engine ->
                for ((i, row) in (evaluation + development).withIndex()) {
                    val paired = i < evaluation.size
                    val tag = if (paired) "CALPAIR" else "CALCHECK"
                    val today = LocalDate.parse(row[2])
                    val dates = (0L until row[3].toLong()).mapTo(linkedSetOf(), today::plusDays)
                    val previous = PreviousCalendar(today, dates, row[6])
                    val current = CalendarQuery(today, dates, row[6], inferDuration = false)
                    val order = when {
                        !paired -> listOf("new")
                        i % 2 == 0 -> listOf("old", "new")
                        else -> listOf("new", "old")
                    }
                    val result = JSONObject().put("id", row[0]).put("language", row[1])
                        .put("category", row[4]).put("expected", row[5]).put("first", order.first())
                    for (variant in order) {
                        val old = variant == "old"
                        val start = SystemClock.elapsedRealtime()
                        val raw = with(ai) {
                            if (old) engine.answer(previous.instructions, previous.prompt, 32,
                                ResponseFormat.regex(previous.pattern), allowEmpty = true)
                            else engine.answer(current.instructions, current.prompt, current.outputTokens,
                                ResponseFormat.regex(current.pattern), allowEmpty = true)
                        }
                        val key = if (old) previous.decode(raw) else current.decode(raw)
                        val actual = try {
                            current.startDate(key)?.toString() ?: "ANY"
                        } catch (_: NoForecastWindow) {
                            "OUTSIDE"
                        } catch (_: NoModelSuggestion) {
                            "INVALID"
                        }
                        result.put(variant, actual).put(variant + "Raw", raw)
                            .put(variant + "Ms", SystemClock.elapsedRealtime() - start)
                    }
                    instrumentation.sendStatus(2, Bundle().apply {
                        putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\n$tag $result\n")
                    })
                }
            }
        }
    }
}

// Fixed-duration protocol from 2af7af52. Keep this reference entirely in the test APK.
private class PreviousCalendar(today: LocalDate, forecastDates: Set<LocalDate>, request: String) {
    private fun weekday(day: DayOfWeek) = day.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
    private fun dayKey(date: LocalDate) = "${weekday(date.dayOfWeek)}_$date"

    // The local date of the request can precede the first forecast interval.
    private val dates = forecastDates.associateBy(::dayKey)
    // Let the decoder name an absent weekday without forcing it to pick a nearby date.
    private val absentWeekdays = DayOfWeek.values().filter { day ->
        forecastDates.none { it.dayOfWeek == day }
    }.map(::weekday)
    val instructions = "Check only the user's request for an explicit start day. " +
        "Answer No for activities without a day, including durations, weather, morning or night alone. " +
        "For a date, weekday or relative day answer Yes_ followed by its calendar key. " +
        "For an unavailable weekday use Yes_ and its English name. For other unavailable dates use Yes_OUTSIDE." +
        " The duration is already set. Identify only the day. Today and tomorrow in any language count as specific days."
    val prompt = buildString {
        append("Today is ${dayKey(today)}. Calendar: ${dates.keys.joinToString(" ")}\n")
        val tomorrow = dayKey(today.plusDays(1))
        append("Tomorrow: ${if (tomorrow in dates) tomorrow else "OUTSIDE"}\n")
        if (absentWeekdays.isNotEmpty()) {
            append("Unavailable weekdays: ${absentWeekdays.joinToString(" ")}\n")
        }
        append("Request: $request\nDoes the request specify a particular day, even if unavailable?")
    }
    private val listed = dates.keys.joinToString("|", "(", ")")
    val pattern = "(No|Yes_${(absentWeekdays + "OUTSIDE" + listed).joinToString("|", "(", ")")})"
    fun decode(raw: String): String {
        val answer = raw.trim()
        if (!Regex(pattern).matches(answer)) return ""
        if (answer == "No") return "ANY"
        val key = answer.removePrefix("Yes_")
        return if (key in absentWeekdays) "OUTSIDE" else key
    }
}
