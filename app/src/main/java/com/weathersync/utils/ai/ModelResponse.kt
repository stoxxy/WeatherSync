package com.weathersync.utils.ai

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

// Constrain the fields and references only. The model supplies both parts of each tip.
internal fun homeSchema(keys: List<String>): String {
    val tip = """{"type":"object","properties":{"action":{"type":"string"},"reason":{"type":"string"}},"required":["action","reason"],"additionalProperties":false}"""
    val fields = keys.joinToString(",") { """"$it":$tip""" }
    val required = Json.encodeToString(keys)
    return """{"type":"object","properties":{$fields},"required":$required,"additionalProperties":false}"""
}

internal fun planSchema(starts: Map<String, Int>, hours: Int?, maxChoices: Int = 3): String {
    require(maxChoices in 1..3)
    val labels = Json.encodeToString(starts.keys.toList())
    val duration = if (hours == null) """{"type":"integer"}""" else """{"type":"integer","enum":[$hours]}"""
    // Ask for the user's goal before the start enum, in the same constrained
    // response. This summary is diagnostic only and never authorizes filtering.
    return """{"type":"object","properties":{"goal":{"type":"string"},"choices":{"type":"array","maxItems":$maxChoices,"items":{"type":"object","properties":{"start":{"type":"string","enum":$labels},"hours":$duration,"reason":{"type":"string"}},"required":["start","hours","reason"],"additionalProperties":false}}},"required":["goal","choices"],"additionalProperties":false}"""
}

private fun response(raw: String) = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
private fun JsonObject.prose(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }
    ?.content?.trim()?.takeIf { it.any(Char::isLetter) && it.none { c -> c == '\n' || c == '\r' } }

// Only presentation punctuation is joined. An absent, truncated or injected field
// cannot supply another role or trigger any synthetic content.
internal fun homeLines(raw: String): String = response(raw)?.entries.orEmpty().mapNotNull { (key, value) ->
    val tip = value as? JsonObject ?: return@mapNotNull null
    if (key.any { !it.isLetterOrDigit() }) return@mapNotNull null
    val action = tip.prose("action")?.trimEnd('.', '。', '!', '！') ?: return@mapNotNull null
    val reason = tip.prose("reason") ?: return@mapNotNull null
    "$key: $action — $reason"
}.joinToString("\n")

internal fun planLines(raw: String, starts: Map<String, Int>): String {
    val choices = response(raw)?.get("choices") as? JsonArray ?: return ""
    if (choices.isEmpty()) return "NONE"
    if (choices.size > 3) return ""
    return choices.mapNotNull { item ->
        val entry = item as? JsonObject ?: return@mapNotNull null
        val label = (entry["start"] as? JsonPrimitive)?.content ?: return@mapNotNull null
        val id = starts[label] ?: return@mapNotNull null
        val hours = (entry["hours"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return@mapNotNull null
        val reason = entry.prose("reason") ?: return@mapNotNull null
        "$id/$hours: $reason"
    }.joinToString("\n")
}
