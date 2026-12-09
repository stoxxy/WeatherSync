package com.weathersync.utils.ai

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ForecastSelectionTest {
    @Test fun lastHourOfSevenDayRequestRemainsEligible() = runTest {
        val seen = mutableSetOf<Int>()
        val chosen = rankForecastHours((0 until 168).toList()) { group ->
            seen.addAll(group)
            group.takeLast(3)
        }
        assertEquals((0 until 168).toSet(), seen)
        assertEquals(listOf(165, 166, 167), chosen)
    }

    @Test fun polishMinuteConstraintFiltersBeforeInference() {
        val now = java.time.LocalDateTime.parse("2026-12-09T15:15")
        val times = (0L until 49L).map { now.toLocalDate().atStartOfDay().plusHours(it) }
        val candidates = requestedHours("Spacer jutro po 16:30", now, times)
        assertEquals((41..47).toList(), candidates)
        assertTrue(requestedHours("Spacer 2027-01-19", now, times).isEmpty())
    }

    @Test fun noSuitableHoursEndsAfterFirstPass() = runTest {
        var calls = 0
        val chosen = rankForecastHours((0 until 48).toList()) {
            calls++
            parseForecastSelection("NONE", it)
        }
        assertTrue(chosen.isEmpty())
        assertEquals(4, calls)
    }

    @Test fun rejectsInventedIdsAndMoreThanThreeChoices() {
        for (invalid in listOf("0,8", "0,1,2,3", "tomorrow", "")) {
            assertTrue(runCatching { parseForecastSelection(invalid, listOf(0,1,2,3)) }.isFailure)
        }
        assertEquals(listOf(2, 1), parseForecastSelection("2,2,1", listOf(1,2)))
    }
}
