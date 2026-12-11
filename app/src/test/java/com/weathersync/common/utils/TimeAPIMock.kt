package com.weathersync.common.utils

import com.weathersync.common.weather.mockEngine
import com.weathersync.utils.TimeAPI
import com.weathersync.utils.TimeAPIResponse
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

fun mockTimeAPI(
    statusCode: HttpStatusCode,
    currTimeMillis: Long,
): TimeAPI {
    val dateString = DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(
        Instant.ofEpochMilli(currTimeMillis).atOffset(ZoneOffset.UTC)
    )
    return TimeAPI(
            engine = mockEngine(
                status = statusCode,
                responseValue = TimeAPIResponse(dateString)
            ),
            monotonicMillis = { 0L }
        )
    }
