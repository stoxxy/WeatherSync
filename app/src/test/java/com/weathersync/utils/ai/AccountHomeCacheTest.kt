package com.weathersync.utils.ai

import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.data.db.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AccountHomeCacheTest {
    @Test fun accountModelAndLocaleChangesInvalidateSuggestions() = runTest {
        val records = mutableMapOf<String, HomeSnapshot>()
        val dao = object : HomeSnapshotDao {
            override suspend fun get(owner: String) = records[owner]
            override suspend fun put(snapshot: HomeSnapshot) { records[snapshot.owner] = snapshot }
        }
        var token: String? = "A|pl|1|gemma3"
        val first = AccountHomeCache(dao, "A") { token }
        val weather = CurrentWeather(locality = "Wrocław", tempUnit = "°C", windSpeedUnit = "km/h", temp = 2.0, windSpeed = 4.0, weatherCode = 45)
        val suggestions = Suggestions(whatToBring = listOf("Kurtka"))
        first.saveSnapshot(weather, suggestions)
        first.saveObservation(weather)
        assertEquals(suggestions, first.getSuggestions())
        val changed = weather.copy(weatherCode = 95)
        first.saveObservation(changed)
        assertEquals(changed, first.getWeather())
        assertNull(first.getSuggestions())
        first.saveSnapshot(changed, suggestions)
        assertNull(AccountHomeCache(dao, "B") { "B|pl|1|gemma3" }.getWeather())
        token = "A|en|2|gemma4"
        assertNull(first.getSuggestions())
        first.saveSnapshot(weather, Suggestions())
        assertEquals("A|pl|1|gemma3", records.getValue("A").contextKey)
        token = null
        assertNull(first.readSnapshot())
    }
}
