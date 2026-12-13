package com.weathersync.utils.ai

import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.Suggestions
import com.weathersync.features.home.data.db.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AccountHomeCacheTest {
    @Test fun automaticRegenerationRequiresSameOwnerAndAnInstalledGeneratorChange() {
        val owner = "A|B"
        val previous = HomeContext.key(owner, "home-advice-5", "pl", 0, "model-a")
        fun changed(version: String = "home-advice-5", locale: String = "pl", units: Long = 0,
                    model: String = "model-a", account: String = owner) =
            HomeContext.adviceGeneratorChanged(owner, previous, HomeContext.key(account, version, locale, units, model))

        assertTrue(changed(version = "home-advice-6"))
        assertTrue(changed(model = "model-b"))
        assertFalse(changed())
        assertFalse(changed(locale = "en"))
        assertFalse(changed(units = 1))
        assertFalse(changed(version = "home-advice-6", model = ""))
        assertFalse(changed(version = "home-advice-6", account = "A"))
        assertFalse(HomeContext.adviceGeneratorChanged(owner, "unknown", previous))
    }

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
        first.saveSnapshot(weather, suggestions) // Earlier inference finishes too late.
        assertEquals(changed, first.getWeather())
        assertNull(first.getSuggestions())
        first.saveSnapshot(changed, suggestions)
        assertEquals(suggestions, first.getSuggestions())
        records["A"] = records.getValue("A").copy(suggestions = "{")
        assertNull(first.getSuggestions())
        assertEquals(changed, first.getWeather())
        assertNull(AccountHomeCache(dao, "B") { "B|pl|1|gemma3" }.getWeather())
        token = "A|en|2|gemma4"
        assertNull(first.getSuggestions())
        first.saveSnapshot(weather, Suggestions())
        assertEquals("A|pl|1|gemma3", records.getValue("A").contextKey)
        token = null
        assertNull(first.readSnapshot())
    }
}
