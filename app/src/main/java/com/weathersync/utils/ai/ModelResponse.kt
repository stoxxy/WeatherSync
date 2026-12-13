package com.weathersync.utils.ai

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

private val relations = listOf("before", "during", "after", "none")

internal fun planSchema(
    starts: Map<String, Int>, hours: Int?, maxChoices: Int = 3, hasTimeline: Boolean = false,
    conditions: Collection<String> = emptyList()
): String {
    require(maxChoices in 1..3)
    val labels = Json.encodeToString(starts.keys.toList())
    val duration = if (hours == null) """{"type":"integer"}""" else """{"type":"integer","enum":[$hours]}"""
    // A timeline label contains only a clock time. Bind the event to an observed
    // condition before generating free text, in the same constrained decoding pass.
    val evidence = if (conditions.isEmpty()) "" else
        ""","condition":{"type":"string","enum":${Json.encodeToString(conditions.toList())}}"""
    val evidenceKey = if (conditions.isEmpty()) "" else ",\"condition\""
    val relation = if (hasTimeline)
        ""","activity_relative_to_weather_event":{"type":"string","enum":${Json.encodeToString(relations)}}""" else ""
    val required = if (hasTimeline) ",\"activity_relative_to_weather_event\"" else ""
    return """{"type":"object","properties":{"choices":{"type":"array","maxItems":$maxChoices,"items":{"type":"object","properties":{"start":{"type":"string","enum":$labels},"hours":$duration$relation$evidence,"reason":{"type":"string"}},"required":["start","hours"$required$evidenceKey,"reason"],"additionalProperties":false}}},"required":["choices"],"additionalProperties":false}"""
}

private fun response(raw: String) = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
private fun JsonObject.prose(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }
    ?.content?.trim()?.takeIf { it.any(Char::isLetter) && it.none { c -> c == '\n' || c == '\r' } }

internal fun planLines(raw: String, starts: Map<String, Int>, hasTimeline: Boolean = false,
                       conditions: Map<Int, String> = emptyMap(), maxChoices: Int = 1): String {
    val choices = response(raw)?.get("choices") as? JsonArray ?: return ""
    if (choices.isEmpty()) return "NONE"
    if (choices.size > maxChoices) return ""
    return choices.mapNotNull { item ->
        val entry = item as? JsonObject ?: return@mapNotNull null
        val label = (entry["start"] as? JsonPrimitive)?.content ?: return@mapNotNull null
        val id = starts[label] ?: return@mapNotNull null
        val hours = (entry["hours"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return@mapNotNull null
        val reason = entry.prose("reason") ?: return@mapNotNull null
        if (hours !in 1..168) return@mapNotNull null
        val relation = if (hasTimeline) {
            val value = entry.prose("activity_relative_to_weather_event") ?: return@mapNotNull null
            if (value !in relations) return@mapNotNull null
            if (conditions.isEmpty()) {
                if (value == "before" || value == "after") return@mapNotNull null
                ""
            } else {
                val cited = entry.prose("condition") ?: return@mapNotNull null
                val within = (id until id + hours).any { conditions[it] == cited }
                if (value == "before" || value == "after") {
                    if (within) return@mapNotNull null
                    val direction = if (value == "before") 1 else -1
                    var at = if (direction == 1) id + hours else id - 1
                    while (at in conditions && conditions[at] != cited) at += direction
                    if (conditions[at] != cited) return@mapNotNull null
                    "/$value@$at"
                } else {
                    if (!within) return@mapNotNull null
                    ""
                }
            }
        } else ""
        // Only a fully parsed JSON field has an explicit end. Do not repair
        // incomplete JSON, bare text, dangling separators or numerical claims.
        val end = if (reason.last().isLetter()) "." else ""
        "$id/$hours$relation: $reason$end"
    }.joinToString("\n")
}
