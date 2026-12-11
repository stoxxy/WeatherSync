package com.weathersync.utils

import com.weathersync.common.TestClock
import com.weathersync.common.utils.mockTimeAPI
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.ResponseException
import io.ktor.client.plugins.ServerResponseException
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Date
import kotlin.test.assertFailsWith

class TimeAPIUnitTests {
    private lateinit var timeApi: TimeAPI
    private val testClock = TestClock()

    private fun setup(statusCode: HttpStatusCode) {
        timeApi = mockTimeAPI(
            statusCode = statusCode,
            currTimeMillis = testClock.millis()
        )
    }

    @Test
    fun getTime_success() = runTest {
        setup(HttpStatusCode.OK)
        val receivedDate = timeApi.getRealDateTime()
        assertEquals(Date(testClock.millis()), receivedDate)
    }
    @Test(expected = ResponseException::class)
    fun getTime_failure() = runTest {
        setup(HttpStatusCode.Forbidden)
        timeApi.getRealDateTime()
    }

    @Test
    fun fractionalSecondsAreParsedAsFractionsOfASecond() = runTest {
        val engine = MockEngine {
            respond("""{"dateTime":"2026-12-11T13:16:02.1234567"}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val clock = TimeAPI(engine, monotonicMillis = { 0L })
        assertEquals(Date.from(Instant.parse("2026-12-11T13:16:02.1234567Z")), clock.getRealDateTime())
    }

    @Test
    fun unavailableTimeServiceUsesFreshHttpsServerDate() = runTest {
        val requestedHosts = mutableListOf<String>()
        val engine = MockEngine { request ->
            requestedHosts += request.url.host
            assertEquals("no-cache, no-store", request.headers[HttpHeaders.CacheControl])
            when (request.url.host) {
                "timeapi.io" -> respond("Bad Gateway", HttpStatusCode.BadGateway)
                "www.google.com" -> {
                    assertEquals("/generate_204", request.url.encodedPath)
                    respond("", HttpStatusCode.NoContent,
                        headersOf(HttpHeaders.Date, "Fri, 11 Dec 2026 13:16:02 GMT"))
                }
                else -> error("Unexpected time provider")
            }
        }
        val clock = TimeAPI(engine, monotonicMillis = { 0L })
        assertEquals(Date.from(Instant.parse("2026-12-11T13:16:02Z")), clock.getRealDateTime())
        assertEquals(listOf("timeapi.io", "www.google.com"), requestedHosts)
    }

    @Test
    fun bothProvidersUnavailableDoNotAuthorizeUsingDeviceTime() = runTest {
        var requests = 0
        val clock = TimeAPI(MockEngine {
            requests++
            respond("Unavailable", HttpStatusCode.ServiceUnavailable)
        }, monotonicMillis = { 0L })
        assertFailsWith<ServerResponseException> { clock.getRealDateTime() }
        assertEquals(2, requests)
    }

    @Test
    fun rejectedAnonymousTimeProviderUsesIndependentServerDate() = runTest {
        val requestedHosts = mutableListOf<String>()
        val clock = TimeAPI(MockEngine { request ->
            requestedHosts += request.url.host
            if (request.url.host == "timeapi.io") respond("Forbidden", HttpStatusCode.Forbidden)
            else respond("", HttpStatusCode.NoContent,
                headersOf(HttpHeaders.Date, "Fri, 11 Dec 2026 13:16:02 GMT"))
        }, monotonicMillis = { 0L })
        assertEquals(Date.from(Instant.parse("2026-12-11T13:16:02Z")), clock.getRealDateTime())
        assertEquals(listOf("timeapi.io", "www.google.com"), requestedHosts)
    }

    @Test
    fun callerCancellationDoesNotStartAnotherNetworkRequest() = runTest {
        var requests = 0
        val clock = TimeAPI(MockEngine {
            requests++
            throw CancellationException("Cancelled by caller")
        }, monotonicMillis = { 0L })
        assertFailsWith<CancellationException> { clock.getRealDateTime() }
        assertEquals(1, requests)
    }

    @Test
    fun cachedNetworkTimeAdvancesByElapsedTimeAndExpiresAfterFiveMinutes() = runTest {
        var elapsed = 1_000L
        var requests = 0
        val clock = TimeAPI(MockEngine {
            requests++
            val date = if (requests == 1) "2026-12-11T13:16:02" else "2026-12-11T13:26:02"
            respond("""{"dateTime":"$date"}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }, monotonicMillis = { elapsed })
        assertEquals(Date.from(Instant.parse("2026-12-11T13:16:02Z")), clock.getRealDateTime())
        elapsed += 90_000
        assertEquals(Date.from(Instant.parse("2026-12-11T13:17:32Z")), clock.getRealDateTime())
        assertEquals(1, requests)
        elapsed += 210_000
        assertEquals(Date.from(Instant.parse("2026-12-11T13:26:02Z")), clock.getRealDateTime())
        assertEquals(2, requests)
    }

    @Test
    fun cachedProxyResponseCannotEstablishNetworkTime() = runTest {
        val clock = TimeAPI(MockEngine { request ->
            if (request.url.host == "timeapi.io") respond("Bad Gateway", HttpStatusCode.BadGateway)
            else respond("", HttpStatusCode.NoContent, headersOf(
                HttpHeaders.Date to listOf("Fri, 11 Dec 2026 13:16:02 GMT"),
                HttpHeaders.Age to listOf("120")
            ))
        }, monotonicMillis = { 0L })
        val failure = assertFailsWith<IllegalStateException> { clock.getRealDateTime() }
        assertTrue(failure.message.orEmpty().contains("Cached network clock"))
    }
}
