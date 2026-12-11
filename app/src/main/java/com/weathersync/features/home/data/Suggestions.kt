package com.weathersync.features.home.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Serializable
@Entity
data class Suggestions(
    @PrimaryKey val uid: Int = 0,
    val recommendedActivities: List<String> = emptyList(),
    val unrecommendedActivities: List<String> = emptyList(),
    val whatToBring: List<String> = emptyList()
)

internal fun Suggestions?.hasAdvice(): Boolean = this != null &&
    (recommendedActivities.isNotEmpty() || unrecommendedActivities.isNotEmpty() || whatToBring.isNotEmpty())

internal fun Suggestions?.hasCompleteAdvice(): Boolean = this != null &&
    recommendedActivities.size == 2 && unrecommendedActivities.size == 2 && whatToBring.size == 2

internal fun Suggestions.tipCount() = recommendedActivities.size + unrecommendedActivities.size + whatToBring.size
