package com.weathersync.utils.weather

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.test.assertFailsWith

class UnitConversionsTest {
    @Test fun canonicalizeWindAliasesAndKeepTheInternationalMileExact() {
        for (alias in listOf("mp/h", "mph", "mi/h")) {
            assertEquals("mi/h", canonicalWindUnit(alias))
            assertEquals(16.09344, convertWindSpeed(10.0, alias, "km/h"), 1e-10)
            assertEquals(10.0, convertWindSpeed(4.4704, "m/s", alias), 1e-10)
        }
        assertEquals(10.0, convertWindSpeed(36.0, "km/h", "m/s"), 1e-10)
        assertFailsWith<IllegalArgumentException> { convertWindSpeed(10.0, "kt", "km/h") }
    }

    @Test fun handleTemperatureOffsetsInBothDirections() {
        assertEquals(32.0, convertTemperature(0.0, "°C", "°F"), 1e-10)
        assertEquals(-10.0, convertTemperature(14.0, "°F", "°C"), 1e-10)
        assertFailsWith<IllegalArgumentException> { convertTemperature(20.0, "F", "°C") }
    }
}
