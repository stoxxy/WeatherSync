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

internal fun planSchema(starts: Map<String, Int>, hours: Int?, maxChoices: Int = 1): String {
    require(maxChoices == 1)
    val labels = Json.encodeToString(starts.keys.toList())
    val allowedHours = hours?.toString() ?: (1..168).joinToString(",")
    val duration = """{"type":"integer","enum":[$allowedHours]}"""
    return """{"type":"object","properties":{"choices":{"type":"array","maxItems":1,"items":{"type":"object","properties":{"start":{"type":"string","enum":$labels},"hours":$duration,"weather_benefit":{"type":"string"}},"required":["start","hours","weather_benefit"],"additionalProperties":false}}},"required":["choices"],"additionalProperties":false}"""
}

private fun response(raw: String) = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
private fun JsonObject.prose(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }
    ?.content?.trim()?.takeIf { it.any(Char::isLetter) && it.none { c -> c == '\n' || c == '\r' } }

internal fun planLines(
    raw: String, starts: Map<String, Int>, events: Map<String, EventReference> = emptyMap()
): String {
    val choices = response(raw)?.get("choices") as? JsonArray ?: return ""
    if (choices.isEmpty()) return "NONE"
    val entry = choices.singleOrNull() as? JsonObject ?: return ""
    if (entry.keys != setOf("start", "hours", "weather_benefit")) return ""
    val label = (entry["start"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return ""
    val id = starts[label] ?: return ""
    val hours = (entry["hours"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return ""
    if (hours !in 1..168) return ""
    val reason = entry.prose("weather_benefit") ?: return ""
    val ref = events[label]
    val relation = if (ref == null) "" else "/${ref.relation}@${ref.row}"
    val end = if (reason.last().isLetter()) "." else ""
    return "$id/$hours$relation: $reason$end"
}
