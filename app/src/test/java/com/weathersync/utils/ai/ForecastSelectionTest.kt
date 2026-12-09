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
