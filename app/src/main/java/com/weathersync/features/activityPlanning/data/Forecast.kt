package com.weathersync.features.activityPlanning.data

import com.weathersync.features.home.data.ObservationArea
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

data class Forecast(
    val forecast: List<SingleForecast>,
    val forecastDays: Int,
    val locality: String,
    val area: ObservationArea? = null
)
data class SingleForecast(
    val time: ForecastValue,
    val temp: ForecastValue,
    val humidity: ForecastValue,
    val apparentTemp: ForecastValue,
    val windSpeed: ForecastValue,
    val precipProb: ForecastValue,
    val weatherCode: ForecastValue,
    val visibility: ForecastValue,
    val pressure: ForecastValue,
    // If rain obscured the initial sky condition, the first dry observation is at the end.
    val conditionAtEnd: Boolean = false,
    // Preserve simultaneous sky/fog information when weatherCode describes precipitation.
    val startSkyCode: Int? = null
)
data class ForecastValue(
    val value: Any,
    val unit: String,
)

@Serializable
data class OpenMeteoForecast(
    @SerialName("hourly_units")
    val forecastUnits: ForecastUnits,
    val hourly: Hourly,
    @Transient
    val locality: String = "",
    // The provider returns UTC points. Old snapshots without this marker used local times.
    val displayZone: String? = null,
    val area: ObservationArea? = null,
    @SerialName("utc_offset_seconds")
    val utcOffsetSeconds: Int = 0
)

@Serializable
data class ForecastUnits(
    val time: String,
    @SerialName("temperature_2m")
    val temp: String,
    @SerialName("relative_humidity_2m")
    val humidity: String,
    @SerialName("apparent_temperature")
    val apparentTemp: String,
    @SerialName("wind_speed_10m")
    val windSpeed: String,
    @SerialName("precipitation_probability")
    val precipProb: String,
    @SerialName("weather_code")
    val weatherCode: String,
    @SerialName("visibility")
    val visibility: String,
    @SerialName("pressure_msl")
    val pressure: String
)
@Serializable
data class Hourly(
    val time: List<String>,
    @SerialName("temperature_2m")
    val temp: List<Double?>,
    @SerialName("relative_humidity_2m")
    val humidity: List<Double?>,
    @SerialName("apparent_temperature")
    val apparentTemp: List<Double?>,
    @SerialName("wind_speed_10m")
    val windSpeed: List<Double?>,
    @SerialName("precipitation_probability")
    val precipProb: List<Double?>,
    @SerialName("weather_code")
    val weatherCode: List<Int?>,
    @SerialName("visibility")
    val visibility: List<Double?>,
    @SerialName("pressure_msl")
    val pressure: List<Double?>
)

fun OpenMeteoForecast.toForecast(forecastDays: Int): Forecast =
    Forecast(intervalRows(forecastDays), forecastDays, locality, area)

private val skyCodes = setOf(0, 1, 2, 3, 45, 48)
private val precipitationCodes = setOf(
    51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 71, 73, 75, 77, 80, 81, 82, 85, 86, 95, 96, 99
)

/**
 * Open-Meteo's hourly precipitation probability and wet WMO codes describe the
 * preceding hour. Temperature, wind, cloud and fog describe the stated instant.
 * https://open-meteo.com/en/docs#hourly_parameter_definition
 *
 * Retain UTC samples in the cache. Build only complete intervals, never pairing
 * samples across a gap. The UI displays local wall times without a UTC offset,
 * so repeated or discontinuous local hours cannot be offered unambiguously.
 */
internal fun OpenMeteoForecast.intervalRows(forecastDays: Int? = null): List<SingleForecast> {
    require(utcOffsetSeconds == 0) { "Expected UTC forecast timestamps" }
    require(hourly.hasAlignedColumns()) { "Forecast columns have different lengths" }
    val zone = displayZone?.let { ZoneId.of(it) } ?: ZoneOffset.UTC
    val times = hourly.time.map { timestamp ->
        runCatching { LocalDateTime.parse(timestamp).toInstant(ZoneOffset.UTC) }.getOrNull()
    }
    require(times.filterNotNull().zipWithNext().all { (a, b) -> a < b }) {
        "Forecast times must increase"
    }
    // Missing data and clock changes remove intervals. Do not make up their count
    // by including later starts outside the requested elapsed time.
    val horizonEnd = forecastDays?.let { days ->
        require(days > 0)
        val first = times.first() ?: return emptyList()
        first.plus(days.toLong(), ChronoUnit.DAYS)
    }
    val units = forecastUnits
    return (0 until times.lastIndex).mapNotNull { i ->
        val start = times[i] ?: return@mapNotNull null
        val end = times[i + 1] ?: return@mapNotNull null
        if (horizonEnd != null && end > horizonEnd) return@mapNotNull null
        if (end != start.plusSeconds(3600)) return@mapNotNull null
        val from = LocalDateTime.ofInstant(start, zone)
        val to = LocalDateTime.ofInstant(end, zone)
        if (to != from.plusHours(1) ||
            zone.rules.getValidOffsets(from).size != 1 || zone.rules.getValidOffsets(to).size != 1
        ) return@mapNotNull null

        val firstCode = hourly.weatherCode[i] ?: return@mapNotNull null
        val lastCode = hourly.weatherCode[i + 1] ?: return@mapNotNull null
        val code = when {
            lastCode in precipitationCodes -> lastCode
            lastCode !in skyCodes -> null
            firstCode in skyCodes -> firstCode
            firstCode in precipitationCodes -> lastCode
            else -> null
        } ?: return@mapNotNull null
        SingleForecast(
            time = ForecastValue(from.toString(), units.time),
            temp = ForecastValue(hourly.temp[i] ?: return@mapNotNull null, units.temp),
            humidity = ForecastValue(hourly.humidity[i] ?: return@mapNotNull null, units.humidity),
            apparentTemp = ForecastValue(hourly.apparentTemp[i] ?: return@mapNotNull null, units.apparentTemp),
            windSpeed = ForecastValue(hourly.windSpeed[i] ?: return@mapNotNull null, units.windSpeed),
            precipProb = ForecastValue(hourly.precipProb[i + 1] ?: return@mapNotNull null, units.precipProb),
            weatherCode = ForecastValue(code, units.weatherCode),
            visibility = ForecastValue(hourly.visibility[i] ?: return@mapNotNull null, units.visibility),
            pressure = ForecastValue(hourly.pressure[i] ?: return@mapNotNull null, units.pressure),
            conditionAtEnd = firstCode in precipitationCodes && lastCode in skyCodes,
            startSkyCode = firstCode.takeIf { it in skyCodes && lastCode in precipitationCodes }
        )
    }
}

internal fun Hourly.hasAlignedColumns() = time.isNotEmpty() &&
    listOf(temp, humidity, apparentTemp, windSpeed, precipProb, weatherCode, visibility, pressure)
        .all { it.size == time.size }
