package com.weathersync.features.home.domain

import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.settings.data.WeatherUnit
import com.weathersync.utils.weather.weatherCodeToDescription
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Only observations supplied by the weather provider. No inferred UV, snow depth or daylight. */
data class AdviceWeather internal constructor(val celsius: Double, val windKmh: Double, val code: Int, val hour: Int?) {
    val storm = code == 95 || code == 96 || code == 99
    val snow = code in 71..77 || code == 85 || code == 86
    val rain = code in 51..55 || code in 61..65 || code in 80..82
    val icy = code == 56 || code == 57 || code == 66 || code == 67
    val fog = code == 45 || code == 48
    val wet = rain || snow || icy || storm
    val highWind = windKmh >= 39
    // Conservative product choices for an optional outing, not a meteorological warning scale.
    val severe = storm || icy || highWind || code in setOf(65, 75, 82, 86) ||
        celsius <= -15 || celsius >= 35 || (rain && celsius <= 0)

    companion object {
        fun from(weather: CurrentWeather): AdviceWeather {
            val wind = canonicalWindUnit(weather.windSpeedUnit)
            require(weather.temp.isFinite() && weather.windSpeed.isFinite() && weather.windSpeed >= 0)
            require(weather.tempUnit in setOf(WeatherUnit.Temperature.Celsius.unitName, WeatherUnit.Temperature.Fahrenheit.unitName))
            require(wind in setOf(WeatherUnit.WindSpeed.KMH.unitName, WeatherUnit.WindSpeed.MS.unitName, WeatherUnit.WindSpeed.MPH.unitName))
            require(weatherCodeToDescription(weather.weatherCode) != "Unknown weather code")
            return AdviceWeather(
                convertTemperature(weather.temp, weather.tempUnit, WeatherUnit.Temperature.Celsius.unitName),
                convertWindSpeed(weather.windSpeed, wind, WeatherUnit.WindSpeed.KMH.unitName),
                weather.weatherCode,
                weather.time?.let { runCatching { LocalDateTime.parse(it, DateTimeFormatter.ISO_DATE_TIME).hour }.getOrNull() }
            )
        }
    }
}
