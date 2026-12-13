package com.weathersync.features.home.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.weathersync.features.home.data.CurrentWeather
import com.weathersync.features.home.data.Suggestions

@Dao
interface CurrentWeatherDAO : HomeCache {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWeather(currentWeather: CurrentWeather)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSuggestions(suggestions: Suggestions)

    @Query("SELECT * FROM CurrentWeather")
    override suspend fun getWeather(): CurrentWeather?
    @Query("SELECT * FROM Suggestions")
    override suspend fun getSuggestions(): Suggestions?

    @androidx.room.Transaction
    override suspend fun replaceObservationUnits(expected: CurrentWeather, converted: CurrentWeather): Boolean {
        if (getWeather() != expected) return false
        insertWeather(converted)
        return true
    }

    @androidx.room.Transaction
    override suspend fun saveSnapshot(weather: CurrentWeather, suggestions: Suggestions) {
        insertWeather(weather)
        insertSuggestions(suggestions)
    }

    @androidx.room.Transaction
    override suspend fun readSnapshot(): CachedHome? =
        getWeather()?.let { CachedHome(it, getSuggestions()) }

    @Query("DELETE FROM CURRENTWEATHER")
    suspend fun deleteWeather()
    @Query("DELETE FROM SUGGESTIONS")
    suspend fun deleteSuggestions()
}
