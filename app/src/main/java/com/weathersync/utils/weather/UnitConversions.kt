package com.weathersync.utils.weather

internal fun canonicalWindUnit(unit: String) = when (unit) {
    "mp/h", "mph" -> "mi/h"
    else -> unit
}

internal fun convertTemperature(temp: Double, from: String, to: String): Double = when {
    from == to -> temp
    from == "°C" && to == "°F" -> temp * 1.8 + 32
    from == "°F" && to == "°C" -> (temp - 32) / 1.8
    else -> throw IllegalArgumentException("Unexpected temperature units")
}

private fun kmhPerUnit(unit: String): Double = when (canonicalWindUnit(unit)) {
    "km/h" -> 1.0
    "m/s" -> 3.6
    "mi/h" -> 1.609344
    else -> throw IllegalArgumentException("Unexpected wind speed units")
}

internal fun convertWindSpeed(speed: Double, from: String, to: String): Double =
    speed * kmhPerUnit(from) / kmhPerUnit(to)
