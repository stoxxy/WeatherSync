package com.weathersync.features.activityPlanning.presentation

import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.utils.weather.limits.GenerationType
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** All editable inputs travel with the exact result. Unconfirmed text is never shown. */
@Serializable
internal data class PlanTicket(
    val activity: String,
    val constraints: PlanConstraintInput,
    val useSaved: Boolean,
    val text: String,
    val firstStart: String,
    val source: String,
    val subscribed: Boolean,
    val createdMillis: Long,
    val createdAt: Long,
    val id: String
) {
    val requestId get() = UUID.fromString(id)
    val start get() = LocalDateTime.parse(firstStart)

    fun expired(elapsed: Long, now: LocalDateTime, wallTime: Long): Boolean {
        if (start < now) return true
        val type = GenerationType.ActivityRecommendations
        val policy = if (subscribed) type.premiumLimitManagerConfig else type.regularLimitManagerConfig
        val lifetime = 0L until TimeUnit.HOURS.toMillis(policy.durationInHours.toLong())
        // A reboot may reset elapsedRealtime. Clock rollback must never extend a retry.
        return elapsed - createdMillis !in lifetime || wallTime - createdAt !in lifetime
    }
}

internal data class ArchivedPlan(val plan: PlanTicket, val confirmed: Boolean)

/** One file per signed-in owner in noBackupFilesDir. Never put a UID in a filename. */
class PlanArchive(
    directory: File,
    owner: String,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val file = File(directory, "plan-${digest(owner)}.json")

    @Serializable private data class Entry(val key: String, val ticket: PlanTicket)
    @Serializable private data class Entries(val previous: Entry? = null, val pending: Entry? = null)

    // Bind to the entire ordered data class, including units, area and every hourly field.
    // Format changes invalidate old entries rather than matching by the display label.
    private fun key(session: String, source: Pair<String, Forecast>) =
        digest("planner-v1", session, source.first, source.second.toString())

    internal suspend fun lookup(
        session: String, source: Pair<String, Forecast>, subscribed: Boolean,
        elapsed: Long, now: LocalDateTime, wallTime: Long
    ): ArchivedPlan? = withContext(dispatcher) {
        val records = lock.withLock { read() }
        val binding = key(session, source)
        fun candidate(entry: Entry?, confirmed: Boolean): ArchivedPlan? {
            if (entry == null || entry.key != binding) return null
            val plan = entry.ticket
            val valid = runCatching {
                (!plan.subscribed || subscribed) && plan.source == source.first &&
                    plan.activity.isNotBlank() && plan.activity.length <= maxActivityInputLength &&
                    plan.constraints.parse(source.second.forecastDays) != null &&
                    plan.text.isNotBlank() && plan.requestId.toString() == plan.id &&
                    plan.start >= now && (confirmed || !plan.expired(elapsed, now, wallTime))
            }.getOrDefault(false)
            return if (valid) ArchivedPlan(plan, confirmed) else null
        }
        candidate(records.pending, false) ?: candidate(records.previous, true)
    }

    /** Persist the UUID and output before sending anything to Firestore. */
    internal suspend fun stage(session: String, source: Pair<String, Forecast>, plan: PlanTicket) =
        withContext(dispatcher) {
            val entry = Entry(key(session, source), plan)
            lock.withLock {
                val records = read()
                if (records.previous?.ticket?.id != plan.id && records.pending != entry) {
                    write(records.copy(pending = entry))
                }
            }
        }

    internal suspend fun confirm(id: String) = withContext(dispatcher) {
        lock.withLock {
            val records = read()
            // An older request finishing late cannot replace a newer pending receipt.
            if (records.pending?.ticket?.id == id) write(Entries(previous = records.pending))
        }
    }

    private fun read(): Entries {
        if (!file.isFile) return Entries()
        val contents = file.readText()
        return runCatching { Json.decodeFromString<Entries>(contents) }.getOrDefault(Entries())
    }

    private fun write(records: Entries) {
        val tmp = File.createTempFile("plan-", ".tmp", file.parentFile)
        try {
            FileOutputStream(tmp).use {
                it.write(Json.encodeToString(records).toByteArray())
                it.fd.sync()
            }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
    }

    private companion object {
        val lock = Mutex()

        fun digest(vararg parts: String): String {
            val hash = MessageDigest.getInstance("SHA-256")
            for (part in parts) {
                hash.update("${part.length}:".toByteArray())
                hash.update(part.toByteArray())
            }
            return hash.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
