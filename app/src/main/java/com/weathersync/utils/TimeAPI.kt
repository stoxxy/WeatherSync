package com.weathersync.utils

import android.os.SystemClock
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

@Serializable
data class TimeAPIResponse(
    val dateTime: String
)

class TimeAPI(
    engine: HttpClientEngine,
    locale: Locale = Locale.getDefault(),
    private val monotonicMillis: () -> Long = SystemClock::elapsedRealtime
) {
    private val utcFormat = DateTimeFormatter.ISO_LOCAL_DATE_TIME.withLocale(locale)
    private val clockLock = Mutex()
    private var serverTime: ServerTime? = null
    private val httpClient = HttpClient(engine) {
        expectSuccess = true
        install(HttpTimeout) {
            requestTimeoutMillis = 4_000
            connectTimeoutMillis = 2_000
            socketTimeoutMillis = 4_000
        }
        install(Logging)
        install(ContentNegotiation) {
            json(Json {
                ignoreUnknownKeys = true
                prettyPrint = true
            })
        }
        defaultRequest {
            url("https://timeapi.io/api/time/current/")
        }
    }

    /** Returns network-verified UTC, advanced by elapsed time between synchronizations. */
    suspend fun getRealDateTime(): Date = clockLock.withLock {
        val cached = serverTime
        if (cached != null) {
            val elapsed = monotonicMillis() - cached.elapsedMillis
            if (elapsed in 0 until 5 * 60_000L) {
                return@withLock Date.from(cached.instant.plusMillis(elapsed))
            }
        }
        val instant = fetchServerTime()
        serverTime = ServerTime(instant, monotonicMillis())
        Date.from(instant)
    }

    private suspend fun fetchServerTime(): Instant = try {
        val value = httpClient.get("zone?timeZone=Etc%2FUTC") {
            header(HttpHeaders.CacheControl, "no-cache, no-store")
        }.body<TimeAPIResponse>().dateTime
        LocalDateTime.parse(value, utcFormat).toInstant(ZoneOffset.UTC)
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        try {
            val response = httpClient.get("https://www.google.com/generate_204") {
                header(HttpHeaders.CacheControl, "no-cache, no-store")
            }
            check(response.status == HttpStatusCode.NoContent) { "Unexpected network clock response" }
            val age = response.headers[HttpHeaders.Age]
            check(age == null || age.toLongOrNull() == 0L) { "Cached network clock response" }
            val date = checkNotNull(response.headers[HttpHeaders.Date]) { "Network clock response has no date" }
            ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
        } catch (fallbackError: Exception) {
            if (fallbackError is CancellationException) throw fallbackError
            fallbackError.addSuppressed(error)
            throw fallbackError
        }
    }

    private data class ServerTime(val instant: Instant, val elapsedMillis: Long)
}
