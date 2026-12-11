package com.weathersync.common.weather

import android.location.Location
import com.weathersync.utils.weather.LocationClient

data class LocationInfo(
    val city: String = "Wroclaw",
    val country: String = "Poland",
    val latitude: Double = 52.52,
    val longitude: Double = 13.405
)
val locationInfo = LocationInfo()
fun mockLocationClient(
    geocoderException: Exception? = null,
    lastLocationException: Exception? = null
): LocationClient = LocationClient(
    currentFix = {
        if (lastLocationException != null) throw lastLocationException
        Location("test").apply {
            latitude = locationInfo.latitude
            longitude = locationInfo.longitude
        }
    },
    lookupLocality = {
        if (geocoderException != null) throw geocoderException
        "${locationInfo.city}, ${locationInfo.country}"
    }
)
