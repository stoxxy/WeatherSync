package com.weathersync.utils.ai

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** The model decodes a single key. Weather, temporal relation and clock cannot
 * be selected from independent lists and subsequently contradict each other. */
internal data class EventReference(val relation: String, val row: Int)

private const val requestedDuration = "requested_duration"

internal fun planSchema(
    starts: Map<String, Int>, hours: Int?, maxChoices: Int = 1, classifyDuration: Boolean = false
): String {
    require(maxChoices == 1)
    require(!classifyDuration || hours == null)
    val labels = Json.encodeToString(starts.keys.toList())
    val field = if (classifyDuration) requestedDuration else "hours"
    val duration = if (classifyDuration) {
        """{"type":"string","enum":["unspecified","one_hour","multiple_hours"]}"""
    } else {
        val allowedHours = hours?.toString() ?: (1..168).joinToString(",")
        """{"type":"integer","enum":[$allowedHours]}"""
    }
    return """{"type":"object","properties":{"choices":{"type":"array","maxItems":1,"items":{"type":"object","properties":{"start":{"type":"string","enum":$labels},"$field":$duration,"weather_benefit":{"type":"string"}},"required":["start","$field","weather_benefit"],"additionalProperties":false}}},"required":["choices"],"additionalProperties":false}"""
}

private fun response(raw: String) = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
private fun JsonObject.prose(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }
    ?.content?.trim()?.takeIf { it.any(Char::isLetter) && it.none { c -> c == '\n' || c == '\r' } }

internal fun planLines(
    raw: String, starts: Map<String, Int>, events: Map<String, EventReference> = emptyMap(),
    classifyDuration: Boolean = false
): String {
    val choices = response(raw)?.get("choices") as? JsonArray ?: return ""
    if (choices.isEmpty()) return "NONE"
    val entry = choices.singleOrNull() as? JsonObject ?: return ""
    val field = if (classifyDuration) requestedDuration else "hours"
    if (entry.keys != setOf("start", field, "weather_benefit")) return ""
    val label = (entry["start"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return ""
    val id = starts[label] ?: return ""
    val reason = entry.prose("weather_benefit") ?: return ""
    val duration = entry[field] as? JsonPrimitive ?: return ""
    val hours = if (classifyDuration) {
        when (duration.takeIf { it.isString }?.content) {
            "unspecified", "one_hour" -> 1
            "multiple_hours" -> throw ConfirmPlanDuration()
            else -> return ""
        }
    } else duration.takeUnless { it.isString }?.intOrNull ?: return ""
    if (hours !in 1..168) return ""
    val ref = events[label]
    val relation = if (ref == null) "" else "/${ref.relation}@${ref.row}"
    val end = if (reason.last().isLetter()) "." else ""
    return "$id/$hours$relation: $reason$end"
}
