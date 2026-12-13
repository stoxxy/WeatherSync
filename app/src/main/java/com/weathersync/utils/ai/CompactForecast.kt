package com.weathersync.utils.ai

import com.weathersync.features.activityPlanning.data.SingleForecast

private fun number(value: Any) = (value as? Number)?.toDouble()
internal fun SingleForecast.usable(): Boolean {
    val amounts = listOf(temp, windSpeed, precipProb, humidity, visibility, apparentTemp, pressure)
    if (!amounts.all { number(it.value)?.isFinite() == true }) return false
    val code = number(weatherCode.value) ?: return false
    if (code != code.toInt().toDouble() || startSkyCode?.let { it !in setOf(0, 1, 2, 3, 45, 48) } == true) return false
    if (humidity.unit != "%" || precipProb.unit != "%" || pressure.unit != "hPa") return false
    return number(precipProb.value)!! in 0.0..100.0 && number(humidity.value)!! in 0.0..100.0 &&
        number(windSpeed.value)!! >= 0 && number(visibility.value)!! >= 0 &&
        code.toInt() in setOf(0,1,2,3,45,48,51,53,55,56,57,61,63,65,66,67,71,73,75,77,80,81,82,85,86,95,96,99)
}
