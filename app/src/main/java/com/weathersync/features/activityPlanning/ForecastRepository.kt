package com.weathersync.features.activityPlanning

import com.weathersync.features.activityPlanning.data.ForecastDates
import com.weathersync.features.activityPlanning.data.OpenMeteoForecast
import com.weathersync.features.home.data.ObservationArea
import com.weathersync.utils.weather.WeatherLocation
import com.weathersync.features.settings.data.SelectedWeatherUnits
import com.weathersync.features.settings.data.WeatherUnit
import com.weathersync.utils.weather.WeatherUnitsManager
import com.weathersync.utils.weather.WeatherRepository
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.get


enum class ForecastDays(val days: Int) {
    PREMIUM(7),
    REGULAR(2)
}

class ForecastRepository(
    engine: HttpClientEngine,
    private val locationClient: WeatherLocation,
    networkLogging: Boolean = false,
    private val selectedUnits: suspend () -> SelectedWeatherUnits
): WeatherRepository {
    constructor(
        engine: HttpClientEngine,
        locationClient: WeatherLocation,
        weatherUnitsManager: WeatherUnitsManager
    ) : this(engine, locationClient, false, weatherUnitsManager::getUnits)

    private val httpClient = getHttpClient(engine, networkLogging)

    internal var saveSnapshot: suspend (OpenMeteoForecast, Int) -> Unit = { _, _ -> }

    suspend fun getForecast(forecastDates: ForecastDates): OpenMeteoForecast {
        val forecast = getHourlyForecast(forecastDates)
        saveSnapshot(forecast, forecastDates.days)
        return forecast
    }

    suspend fun getHourlyForecast(forecastDates: ForecastDates): OpenMeteoForecast {
        val coordinates = locationClient.getCoordinates()
        val fetchedUnits = selectedUnits()
        // all parameters except temperature, wind speed and visibility are available in only 1 unit format
        val requestUrl =
            "forecast?start_hour=${forecastDates.startDate}&end_hour=${forecastDates.endDate}" +
                    "&latitude=${coordinates.lat}&longitude=${coordinates.lon}" +
                    "&temperature_unit=${fetchedUnits.temp.weatherApiUnitName}&wind_speed_unit=${fetchedUnits.windSpeed.weatherApiUnitName}" +
                    "&timezone=GMT&hourly=temperature_2m,relative_humidity_2m,apparent_temperature," +
                    "wind_speed_10m,precipitation_probability,weather_code,visibility,pressure_msl"
        val forecast = httpClient.get(requestUrl).body<OpenMeteoForecast>()
        return forecast.copy(
            forecastUnits = forecast.forecastUnits.copy(
                temp = fetchedUnits.temp.unitName,
                apparentTemp = fetchedUnits.temp.unitName,
                windSpeed = fetchedUnits.windSpeed.unitName,
                visibility = fetchedUnits.visibility.unitName
            ),
            hourly = forecast.hourly.copy(
                visibility = forecast.hourly.visibility.map { metres ->
                    metres?.let { convertVisibility(it, fetchedUnits.visibility) }
                }
            ),
            locality = coordinates.locality,
            area = ObservationArea.from(coordinates.lat, coordinates.lon),
            displayZone = timezone.id
        )
    }
    private fun convertVisibility(visibilityInMeters: Double, unit: WeatherUnit.Visibility): Double {
        return when (unit) {
            WeatherUnit.Visibility.Kilometers -> visibilityInMeters / 1000
            WeatherUnit.Visibility.Miles -> visibilityInMeters * 0.000621371
            WeatherUnit.Visibility.Meters -> visibilityInMeters
        }.toDouble().round(1)
    }
}
