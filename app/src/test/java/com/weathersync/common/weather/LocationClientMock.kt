package com.weathersync.common.weather

import android.location.Address
import android.location.Location
import android.os.SystemClock
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.tasks.OnFailureListener
import com.google.android.gms.tasks.OnSuccessListener
import com.google.android.gms.tasks.Task
import com.weathersync.utils.weather.LocationClient
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import java.util.Locale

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
): LocationClient {
    if (SystemClock.elapsedRealtimeNanos() == 0L) SystemClock.sleep(1)
    val location = Location("test").apply {
        latitude = locationInfo.latitude
        longitude = locationInfo.longitude
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
    }
    val task = mockk<Task<Location>>()
    every { task.addOnSuccessListener(any()) } answers {
        val listener = it.invocation.args[0] as OnSuccessListener<Location>
        if (lastLocationException == null) listener.onSuccess(location)
        task
    }
    every { task.addOnFailureListener(any()) } answers {
        val listener = it.invocation.args[0] as OnFailureListener
        if (lastLocationException != null) listener.onFailure(lastLocationException)
        task
    }
    val fusedLocationProviderClient = mockk<FusedLocationProviderClient> {
        every { lastLocation } returns task
    }
    val addresses = listOf(Address(Locale.ENGLISH).apply {
        locality = locationInfo.city
        countryName = locationInfo.country
    })
    return LocationClient(
        fusedLocationProviderClient = fusedLocationProviderClient,
        geocoder = mockk {
            every { getFromLocation(locationInfo.latitude, locationInfo.longitude, 1) } answers {
                if (geocoderException != null) throw geocoderException
                addresses
            }
        },
        geocodingDispatcher = Dispatchers.Unconfined
    )
}
