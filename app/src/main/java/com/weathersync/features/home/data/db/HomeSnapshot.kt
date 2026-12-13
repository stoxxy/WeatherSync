package com.weathersync.features.home.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.Suggestions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@androidx.room.Database(entities = [HomeSnapshot::class], version = 1, exportSchema = false)
internal abstract class AccountWeatherDB : androidx.room.RoomDatabase() {
    abstract fun homeSnapshots(): HomeSnapshotDao
}

internal class HomeContext(
    val modelRevisions: StateFlow<String> = MutableStateFlow(""),
    private val read: () -> String?
) {
    fun token() = read()

    companion object {
        // Keep the installed model revision last for compatibility with existing Room rows.
        fun key(owner: String, version: String, locale: String, units: Long, model: String) =
            listOf(owner, version, locale, units, model).joinToString("|")

        fun adviceGeneratorChanged(owner: String, previous: String, current: String): Boolean {
            val before = generatorRevision(owner, previous) ?: return false
            val now = generatorRevision(owner, current) ?: return false
            return now.model.isNotEmpty() && before != now
        }

        private data class GeneratorRevision(val contract: String, val model: String)

        private fun generatorRevision(owner: String, key: String): GeneratorRevision? {
            val prefix = "$owner|"
            if (!key.startsWith(prefix)) return null
            val fields = key.removePrefix(prefix).split('|')
            if (fields.size != 4 || fields.first().isEmpty()) return null
            return GeneratorRevision(contract = fields.first(), model = fields.last())
        }
    }
}

data class CachedHome(
    val weather: CurrentWeather,
    val suggestions: Suggestions?,
    val adviceGeneratorChanged: Boolean = false
)

interface HomeCache {
    suspend fun saveObservation(weather: CurrentWeather) {}
    suspend fun replaceObservationUnits(expected: CurrentWeather, converted: CurrentWeather): Boolean
    suspend fun getWeather(): CurrentWeather?
    suspend fun getSuggestions(): Suggestions?
    suspend fun readSnapshot(): CachedHome?
    suspend fun saveSnapshot(weather: CurrentWeather, suggestions: Suggestions)
}

@Entity
data class HomeSnapshot(
    @PrimaryKey val owner: String,
    val contextKey: String,
    val weather: String,
    val suggestions: String
)

@Dao
interface HomeSnapshotDao {
    @Query("SELECT * FROM HomeSnapshot WHERE owner = :owner")
    suspend fun get(owner: String): HomeSnapshot?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(snapshot: HomeSnapshot)

    @androidx.room.Transaction
    suspend fun updateObservation(observation: HomeSnapshot) {
        val previous = get(observation.owner)
        if (previous?.weather != observation.weather || previous.contextKey != observation.contextKey) put(observation)
    }

    // Preserve the generator key and advice until the new model actually succeeds.
    // Compare the original values before rounding, since two observations may round alike.
    @androidx.room.Transaction
    suspend fun replaceObservationUnits(owner: String, expected: String, converted: String): Boolean {
        val existing = get(owner) ?: return false
        if (existing.weather != expected) return false
        put(existing.copy(weather = converted))
        return true
    }

    // Inference can outlive a different Home instance's weather fetch. Test and replace in
    // the same Room transaction so late tips cannot roll the stored observation back.
    @androidx.room.Transaction
    suspend fun attachAdvice(snapshot: HomeSnapshot) {
        val existing = get(snapshot.owner)
        if (existing != null && existing.weather != snapshot.weather) return
        put(snapshot)
    }
}

/** The owner is captured when the feature is created, including for writes finishing after sign-out. */
internal class AccountHomeCache(
    private val dao: HomeSnapshotDao,
    private val owner: String?,
    private val contextKey: () -> String?
) : HomeCache {
    private val originalKey = contextKey()

    override suspend fun readSnapshot(): CachedHome? {
        val key = contextKey() ?: return null
        val account = owner ?: return null
        val row = dao.get(account) ?: return null
        if (contextKey() != key) return null
        return runCatching {
            val weather = Json.decodeFromString<CurrentWeather>(row.weather)
            val suggestions = if (key == row.contextKey && row.suggestions.isNotEmpty()) {
                // A failed advice migration must not also discard the weather.
                runCatching { Json.decodeFromString<Suggestions>(row.suggestions) }.getOrNull()
            } else null
            CachedHome(weather, suggestions, HomeContext.adviceGeneratorChanged(account, row.contextKey, key))
        }.getOrNull()
    }

    override suspend fun getWeather() = readSnapshot()?.weather
    override suspend fun getSuggestions() = readSnapshot()?.suggestions

    override suspend fun saveObservation(weather: CurrentWeather) {
        if (owner == null || originalKey == null || originalKey != contextKey()) return
        dao.updateObservation(HomeSnapshot(owner, originalKey, Json.encodeToString(weather), ""))
    }

    override suspend fun replaceObservationUnits(expected: CurrentWeather, converted: CurrentWeather): Boolean {
        if (owner == null || originalKey == null || originalKey != contextKey()) return false
        return dao.replaceObservationUnits(owner, Json.encodeToString(expected), Json.encodeToString(converted))
    }

    override suspend fun saveSnapshot(weather: CurrentWeather, suggestions: Suggestions) {
        if (owner == null || originalKey == null || originalKey != contextKey()) return
        dao.attachAdvice(HomeSnapshot(owner, originalKey, Json.encodeToString(weather), Json.encodeToString(suggestions)))
    }
}
