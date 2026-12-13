package com.weathersync.utils.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

// Only the roles and forecast references are constrained. The model supplies all prose.
internal fun homeSchema(keys: List<String>): String {
    val fields = keys.joinToString(",") { """"$it":{"type":"string"}""" }
    val required = keys.joinToString(",") { """"$it"""" }
    return """{"type":"object","properties":{$fields},"required":[$required],"additionalProperties":false}"""
}

internal fun planSchema(starts: List<Int>): String {
    val ids = starts.joinToString(",")
    return """{"type":"object","properties":{"choices":{"type":"array","maxItems":3,"items":{"type":"object","properties":{"id":{"type":"integer","enum":[$ids]},"hours":{"type":"integer"},"reason":{"type":"string"}},"required":["id","hours","reason"],"additionalProperties":false}}},"required":["choices"],"additionalProperties":false}"""
}

private fun response(raw: String) = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()

// Decode only the transport envelope. Never fill an absent role, rewrite a sentence,
// or let a newline in a value supply a different role.
internal fun homeLines(raw: String): String = response(raw)?.entries.orEmpty().mapNotNull { (key, value) ->
    val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
    if (key.any { !it.isLetterOrDigit() } || '\n' in text || '\r' in text) null else "$key: $text"
}.joinToString("\n")

internal fun planLines(raw: String): String {
    val choices = response(raw)?.get("choices") as? JsonArray ?: return ""
    if (choices.isEmpty()) return "NONE"
    if (choices.size > 3) return ""
    return choices.mapNotNull { item ->
        val entry = item as? JsonObject ?: return@mapNotNull null
        val id = (entry["id"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
        val hours = (entry["hours"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
        val reason = (entry["reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
        if ('\n' in reason || '\r' in reason) null else "$id/$hours: $reason"
    }.joinToString("\n")
}
