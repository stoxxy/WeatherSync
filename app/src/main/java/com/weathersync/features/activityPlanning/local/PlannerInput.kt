package com.weathersync.features.activityPlanning.local

import com.weathersync.features.activityPlanning.data.OpenMeteoForecast
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

internal const val MAX_ACTIVITY_LENGTH = 80

internal data class PlannerHour(
    val time: LocalDateTime,
    val temperature: Double,
    val windSpeed: Double,
    val rainChance: Int,
    val weatherCode: Int
)

internal enum class ActivityProfile { GENERAL, DRONE }

internal class PlannerInput private constructor(
    val hours: List<PlannerHour>,
    private val temperatureUnit: String,
    private val windUnit: String,
    private val profile: ActivityProfile
) {
    fun prompt(activity: String, now: LocalDateTime): String = buildString {
        val safeActivity = activity.trim()
            .replace(Regex("[\\p{Cntrl}|,;]+"), " ")
            .replace(Regex("\\s+"), " ")
            .take(MAX_ACTIVITY_LENGTH)
        val profileName = if (profile == ActivityProfile.DRONE) "drone" else "general"
        val today = "${now.dayOfWeek.name.take(3)}${now.monthValue}/${now.dayOfMonth}"
        appendLine("A=$safeActivity;P=$profileName;N=$today")
        appendLine("i,d,h,t${temperatureUnit.shortName()},w${windUnit.shortName()},r%,x")
        hours.forEachIndexed { index, hour ->
            val dayOffset = ChronoUnit.DAYS.between(
                now.toLocalDate(),
                hour.time.toLocalDate()
            )
            appendLine(
                "${index + 1},$dayOffset,${hour.time.hour}," +
                    "${hour.temperature.roundToInt()},${hour.windSpeed.roundToInt()}," +
                    "${hour.rainChance},${hour.weatherCode.compactCondition()}"
            )
        }
    }

    fun selectedHour(reply: String): PlannerHour? {
        val answer = reply.trim()
        if (answer == "NONE") return null
        val index = answer.toIntOrNull()
        require(index != null && index.toString() == answer && index in 1..hours.size) {
            "The model returned an invalid forecast ID"
        }
        return hours[index - 1]
    }

    companion object {
        private val supportedWeatherCodes = setOf(
            0, 1, 2, 3, 45, 48, 51, 53, 55, 56, 57, 61, 63, 65, 66, 67,
            71, 73, 75, 77, 80, 81, 82, 85, 86, 95, 96, 99
        )
        private val droneUnsafeWeatherCodes = (45..99).toSet()

        fun from(
            source: OpenMeteoForecast,
            now: LocalDateTime,
            profile: ActivityProfile = ActivityProfile.GENERAL,
            droneMaxWindKmh: Double = 36.0
        ): PlannerInput {
            require(
                profile != ActivityProfile.DRONE ||
                    droneMaxWindKmh.isFinite() && droneMaxWindKmh in 1.0..100.0
            ) { "Invalid drone wind limit" }
            require(source.forecastUnits.temp in setOf("°C", "°F")) {
                "Unsupported temperature unit"
            }
            require(source.forecastUnits.windSpeed in setOf("km/h", "m/s", "mi/h", "mp/h")) {
                "Unsupported wind-speed unit"
            }

            val hourly = source.hourly
            val count = hourly.time.size
            require(count in 1..170) { "Unexpected forecast length" }
            require(
                hourly.temp.size == count &&
                    hourly.windSpeed.size == count &&
                    hourly.precipProb.size == count &&
                    hourly.weatherCode.size == count
            ) { "Forecast columns have different lengths" }

            val safeHours = hourly.time.indices.mapNotNull { index ->
                val time = runCatching { LocalDateTime.parse(hourly.time[index]) }.getOrNull()
                    ?: return@mapNotNull null
                val temperature = hourly.temp[index]
                val wind = hourly.windSpeed[index]
                val rain = hourly.precipProb[index]
                val code = hourly.weatherCode[index]

                if (
                    time.isBefore(now) ||
                    code !in supportedWeatherCodes ||
                    code in setOf(95, 96, 99) ||
                    !temperatureIsPlausible(temperature, source.forecastUnits.temp) ||
                    !windIsPlausible(wind, source.forecastUnits.windSpeed) ||
                    !rain.isFinite() ||
                    rain !in 0.0..100.0 ||
                    !safeFor(
                        profile,
                        wind,
                        source.forecastUnits.windSpeed,
                        rain,
                        code,
                        droneMaxWindKmh
                    )
                ) {
                    null
                } else {
                    PlannerHour(time, temperature, wind, rain.roundToInt(), code)
                }
            }.distinctBy { it.time }.sortedBy { it.time }

            return PlannerInput(
                hours = safeHours.compactCandidates(
                    limit = MAX_MODEL_HOURS,
                    windUnit = source.forecastUnits.windSpeed
                ),
                temperatureUnit = source.forecastUnits.temp,
                windUnit = source.forecastUnits.windSpeed,
                profile = profile
            )
        }

        private fun List<PlannerHour>.compactCandidates(
            limit: Int,
            windUnit: String
        ): List<PlannerHour> {
            if (size <= limit) return this

            // Preserve the best weather window on every date, then use the remaining
            // budget for chronological coverage so the model still sees different times.
            val bestPerDay = groupBy { it.time.toLocalDate() }
                .values
                .mapNotNull { day ->
                    day.minWithOrNull(
                        compareBy<PlannerHour>({ it.weatherPenalty(windUnit) }, { it.time })
                    )
                }
            val selected = bestPerDay.take(limit).toMutableSet()
            selected += filterNot(selected::contains).evenlySampled(limit - selected.size)
            return selected.sortedBy { it.time }
        }

        private fun List<PlannerHour>.evenlySampled(limit: Int): List<PlannerHour> {
            if (limit <= 0) return emptyList()
            if (size <= limit) return this
            if (limit == 1) return listOf(first())
            return List(limit) { slot ->
                val index = (slot.toLong() * lastIndex / (limit - 1)).toInt()
                this[index]
            }
        }

        private fun PlannerHour.weatherPenalty(windUnit: String): Double {
            val windKmh = when (windUnit) {
                "km/h" -> windSpeed
                "m/s" -> windSpeed * 3.6
                "mi/h", "mp/h" -> windSpeed * 1.609344
                else -> Double.POSITIVE_INFINITY
            }
            val conditionPenalty = when (weatherCode) {
                0 -> 0
                1 -> 2
                2 -> 5
                3 -> 8
                51, 53, 55 -> 30
                45, 48 -> 40
                56, 57 -> 55
                71, 73, 75, 77 -> 65
                61, 63, 65 -> 70
                80, 81, 82 -> 80
                85, 86 -> 85
                66, 67 -> 90
                else -> 1_000
            }
            return rainChance * 10.0 + windKmh + conditionPenalty
        }

        private fun String.shortName(): String = when (this) {
            "°C" -> "C"
            "°F" -> "F"
            "km/h" -> "Kmh"
            "m/s" -> "Ms"
            "mi/h", "mp/h" -> "Mph"
            else -> error("Unsupported forecast unit")
        }

        private fun Int.compactCondition(): String = when (this) {
            0, 1 -> "clear"
            2 -> "cloud"
            3 -> "overcast"
            45, 48 -> "fog"
            51 -> "drizzle1"
            53 -> "drizzle2"
            55 -> "drizzle3"
            56, 66 -> "ice1"
            57, 67 -> "ice3"
            61 -> "rain1"
            63 -> "rain2"
            65 -> "rain3"
            71, 85 -> "snow1"
            73, 77 -> "snow2"
            75, 86 -> "snow3"
            80 -> "shower1"
            81 -> "shower2"
            82 -> "shower3"
            else -> error("Unsupported weather code")
        }

        private fun safeFor(
            profile: ActivityProfile,
            wind: Double,
            windUnit: String,
            rainChance: Double,
            weatherCode: Int,
            droneMaxWindKmh: Double
        ): Boolean {
            if (profile == ActivityProfile.GENERAL) return true
            val windKmh = when (windUnit) {
                "km/h" -> wind
                "m/s" -> wind * 3.6
                "mi/h", "mp/h" -> wind * 1.609344
                else -> return false
            }
            return windKmh <= droneMaxWindKmh &&
                rainChance <= DRONE_MAX_RAIN_CHANCE_PERCENT &&
                weatherCode !in droneUnsafeWeatherCodes
        }

        private fun temperatureIsPlausible(value: Double, unit: String): Boolean {
            if (!value.isFinite()) return false
            return when (unit) {
                "°C" -> value in -100.0..70.0
                "°F" -> value in -148.0..158.0
                else -> false
            }
        }

        private fun windIsPlausible(value: Double, unit: String): Boolean {
            if (!value.isFinite()) return false
            return when (unit) {
                "km/h" -> value in 0.0..500.0
                "m/s" -> value in 0.0..140.0
                "mi/h", "mp/h" -> value in 0.0..310.0
                else -> false
            }
        }

        private const val DRONE_MAX_RAIN_CHANCE_PERCENT = 10.0
        private const val MAX_MODEL_HOURS = 12
    }
}
