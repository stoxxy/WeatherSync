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
    val start = """{"type":"string","enum":$labels}"""
    val reason = """{"type":"string"}"""
    // Read the user's intent before generating a weather key. The requested
    // duration belongs to the whole request, even when no start is returned.
    val choice = when {
        classifyDuration ->
            """{"type":"object","properties":{"start":$start,"weather_benefit":$reason},"required":["start","weather_benefit"],"additionalProperties":false}"""
        hours == null -> {
            // With the full forecast in one context the model can infer an
            // exact duration. Decode it before it sees its own selected ID.
            val inferred = """{"type":"integer","enum":[${(1..168).joinToString(",")}]}"""
            """{"type":"object","properties":{"hours":$inferred,"start":$start,"weather_benefit":$reason},"required":["hours","start","weather_benefit"],"additionalProperties":false}"""
        }
        else -> {
            val fixed = """{"type":"integer","enum":[$hours]}"""
            """{"type":"object","properties":{"start":$start,"hours":$fixed,"weather_benefit":$reason},"required":["start","hours","weather_benefit"],"additionalProperties":false}"""
        }
    }
    val choices = """{"type":"array","maxItems":1,"items":$choice}"""
    if (!classifyDuration) {
        return """{"type":"object","properties":{"choices":$choices},"required":["choices"],"additionalProperties":false}"""
    }
    val intent = """{"type":"string","enum":["unspecified","one_hour","multiple_hours"]}"""
    return """{"type":"object","properties":{"$requestedDuration":$intent,"choices":$choices},"required":["$requestedDuration","choices"],"additionalProperties":false}"""
}

private fun response(raw: String) = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
private fun JsonObject.prose(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }
    ?.content?.trim()?.takeIf { it.any(Char::isLetter) && it.none { c -> c == '\n' || c == '\r' } }

internal fun planLines(
    raw: String, starts: Map<String, Int>, events: Map<String, EventReference> = emptyMap(),
    classifyDuration: Boolean = false
): String {
    val root = response(raw) ?: return ""
    val choices = root["choices"] as? JsonArray ?: return ""
    if (classifyDuration) {
        if (root.keys != setOf(requestedDuration, "choices")) return ""
        val duration = root[requestedDuration] as? JsonPrimitive ?: return ""
        when (duration.takeIf { it.isString }?.content) {
            "multiple_hours" -> throw ConfirmPlanDuration()
            "unspecified", "one_hour" -> Unit
            else -> return ""
        }
    }
    if (choices.isEmpty()) return "NONE"
    val entry = choices.singleOrNull() as? JsonObject ?: return ""
    val expected = if (classifyDuration) setOf("start", "weather_benefit") else setOf("start", "hours", "weather_benefit")
    if (entry.keys != expected) return ""
    val label = (entry["start"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return ""
    val id = starts[label] ?: return ""
    val reason = entry.prose("weather_benefit") ?: return ""
    val hours = if (classifyDuration) 1 else
        (entry["hours"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return ""
    if (hours !in 1..168) return ""
    val ref = events[label]
    val relation = if (ref == null) "" else "/${ref.relation}@${ref.row}"
    val end = if (reason.last().isLetter()) "." else ""
    return "$id/$hours$relation: $reason$end"
}
