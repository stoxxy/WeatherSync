package com.weathersync.utils.ai

internal fun parseForecastSelection(reply: String, allowed: List<Int>): List<Int> {
    if (reply.trim() == "NONE") return emptyList()
    val ids = reply.trim().split(',').map { it.trim().toInt() }
    require(ids.size in 1..3 && ids.all { it in allowed }) { "Invalid forecast selection" }
    return ids.distinct()
}

/** Evaluate all hours before comparing the winners across batches in the same model session. */
internal suspend fun rankForecastHours(
    candidates: List<Int>,
    select: suspend (List<Int>) -> List<Int>
): List<Int> {
    var pool = candidates
    while (pool.size > 12) {
        pool = pool.chunked(12).flatMap { select(it) }
    }
    return if (pool.isEmpty()) emptyList() else select(pool)
}
