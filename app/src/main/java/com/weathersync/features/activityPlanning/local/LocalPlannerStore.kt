package com.weathersync.features.activityPlanning.local

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import android.system.Os
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.weathersync.features.activityPlanning.data.OpenMeteoForecast
import com.weathersync.features.activityPlanning.data.toForecast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.max

private val SAVED_FORECAST_FRESH_FOR: Duration = Duration.ofHours(6)
private val SAVED_FORECAST_USABLE_FOR: Duration = Duration.ofHours(24)

@Serializable
internal data class SavedForecast(
    val data: OpenMeteoForecast,
    val locality: String,
    val zone: String,
    @Serializable(with = InstantAsStringSerializer::class)
    val fetchedAt: Instant,
    val days: Int
) {
    fun isFresh(now: Instant = Instant.now()): Boolean {
        val age = Duration.between(fetchedAt, now)
        return !age.isNegative && age < SAVED_FORECAST_FRESH_FOR
    }

    fun isUsable(now: Instant = Instant.now()): Boolean {
        val age = Duration.between(fetchedAt, now)
        return !age.isNegative && age < SAVED_FORECAST_USABLE_FOR
    }
}

internal object InstantAsStringSerializer : KSerializer<Instant> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("Instant", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): Instant = Instant.parse(decoder.decodeString())
}

internal class MissingLocalModel : Exception("Import a local model")

internal class InsufficientMemoryException(
    val availableMb: Long,
    val requiredMb: Long
) : Exception()

// Two imports may have the same size and timestamp. Atomic replacement gives the new
// file a different inode. Include ctime to invalidate the receipt on in-place writes.
private fun modelStamp(file: File): String? = runCatching {
    val stat = Os.stat(file.absolutePath)
    if (stat.st_ino == 0L) null else with(stat) {
        "$st_dev-$st_ino-$st_size-${st_mtim.tv_sec}-${st_mtim.tv_nsec}-${st_ctim.tv_sec}-${st_ctim.tv_nsec}"
    }
}.getOrNull()

/** The model and receipt live in the app's private no-backup directory. Caller holds the engine lock. */
internal class VerifiedModelFile(
    private val file: File,
    private val expectedSize: Long = 2_588_147_712L,
    private val expectedSha256: String = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c",
    private val stamp: (File) -> String? = ::modelStamp
) {
    private val receipt = File(file.parentFile, "${file.name}.verified")

    suspend fun install(source: InputStream, validate: suspend (File, Boolean) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        var recognized = false
        installLocalModel(DigestInputStream(source, digest), file) { candidate ->
            recognized = candidate.length() == expectedSize && digest.matches()
            validate(candidate, recognized)
        }
        // Only publish after successful validation and rename. An interrupted or failed
        // cache write costs one rehash on the next request, never a failed model import.
        if (recognized) {
            stamp(file)?.let(::remember)
        } else {
            runCatching { receipt.delete() }
        }
    }

    suspend fun isRecognized(): Boolean {
        if (file.length() != expectedSize) return false
        val identity = stamp(file)
        if (identity != null && matchesReceipt(identity)) return true

        // Legacy imports and externally provisioned test fixtures have no receipt.
        val digest = MessageDigest.getInstance("SHA-256")
        val context = currentCoroutineContext()
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                context.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        if (!digest.matches() || stamp(file) != identity) return false
        if (identity != null) remember(identity)
        return true
    }

    private fun MessageDigest.matches() = digest().joinToString("") { "%02x".format(it) } == expectedSha256

    private fun matchesReceipt(identity: String) = runCatching {
        receipt.isFile && receipt.length() < 512 && receipt.readText() == "$identity:$expectedSha256"
    }.getOrDefault(false)

    private fun remember(identity: String) {
        runCatching { receipt.writeText("$identity:$expectedSha256") }
    }
}

internal class LocalPlannerStore(
    private val context: Context,
    internal val modelContextTokens: Int = MODEL_CONTEXT_TOKENS
) {
    init {
        require(modelContextTokens in 256..32_768)
    }
    private val lock = Mutex()
    private val forecastLock = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val modelFile = File(context.noBackupFilesDir, "planner.litertlm")
    private val e2b = VerifiedModelFile(modelFile)
    private val forecastFile = File(context.noBackupFilesDir, "planner_forecast.json")
    private val _modelRevisions = MutableStateFlow(modelRevision())
    val modelRevisions = _modelRevisions.asStateFlow()

    fun modelRevision() = if (hasModel()) modelStamp(modelFile) ?: "${modelFile.length()}-${modelFile.lastModified()}" else ""

    fun hasModel(): Boolean = modelFile.isFile && modelFile.length() > MODEL_PREFIX_SIZE

    suspend fun importModel(uri: Uri): Unit = withContext(Dispatchers.IO) {
        lock.withLock {
            val source = requireNotNull(context.contentResolver.openInputStream(uri)) { "The selected model cannot be opened" }
            source.use {
                e2b.install(source) { candidate, recognized ->
                    runTextEngine(candidate, recognized) { engine ->
                        engine.createConversation(ConversationConfig()).use { }
                    }
                }
            }
            _modelRevisions.value = modelRevision()
        }
    }

    suspend fun readForecast(): SavedForecast? = withContext(Dispatchers.IO) {
        forecastLock.withLock {
            if (!forecastFile.isFile) return@withLock null
            runCatching { json.decodeFromString<SavedForecast>(forecastFile.readText()) }.getOrNull()
                ?.takeIf { it.data.displayZone == it.zone }
        }
    }

    suspend fun saveForecast(snapshot: SavedForecast) = withContext(Dispatchers.IO) {
        require(snapshot.data.displayZone == snapshot.zone &&
            snapshot.data.toForecast(snapshot.days).forecast.isNotEmpty()
        ) { "Incomplete forecast" }
        forecastLock.withLock {
            val temporary = File(context.noBackupFilesDir, "planner-forecast-${System.currentTimeMillis()}.tmp")
            temporary.writeText(json.encodeToString(snapshot))
            moveAtomically(temporary, forecastFile)
        }
    }

    suspend fun <T> withTextEngine(block: suspend (Engine) -> T): T = withContext(Dispatchers.Default) {
        lock.withLock {
            if (!hasModel()) throw MissingLocalModel()
            runTextEngine(modelFile, block = block)
        }
    }

    @OptIn(ExperimentalApi::class)
    private suspend fun <T> runTextEngine(
        file: File,
        importRecognized: Boolean? = null,
        block: suspend (Engine) -> T
    ): T {
        requireMemoryHeadroom(file, importRecognized)
        return try {
            ExperimentalFlags.enableBenchmark = com.weathersync.BuildConfig.DEBUG
            val started = SystemClock.elapsedRealtime()
            val engine = Engine(EngineConfig(
                modelPath = file.absolutePath,
                backend = Backend.CPU(),
                maxNumTokens = modelContextTokens,
                cacheDir = modelCacheDirectory(file).absolutePath
            ))
            try {
                engine.initialize()
                if (com.weathersync.BuildConfig.DEBUG) android.util.Log.i("WeatherSyncAI",
                    "CPU initMs=${SystemClock.elapsedRealtime() - started} modelBytes=${file.length()}")
                block(engine)
            } finally {
                if (com.weathersync.BuildConfig.DEBUG) android.util.Log.i("WeatherSyncAI",
                    "requestMs=${SystemClock.elapsedRealtime() - started} sampledPssKiB=${Debug.getPss()}")
                if (engine.isInitialized()) engine.close()
            }
        } catch (e: OutOfMemoryError) {
            throw IllegalStateException("Local inference exhausted memory", e)
        } catch (e: LinkageError) {
            throw IllegalStateException("Local inference runtime unavailable", e)
        }
    }

    private suspend fun requireMemoryHeadroom(file: File, importRecognized: Boolean? = null) {
        val started = SystemClock.elapsedRealtime()
        val recognized = importRecognized ?: e2b.isRecognized()
        val manager = context.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        if (com.weathersync.BuildConfig.DEBUG) android.util.Log.i("WeatherSyncAI",
            "preflightMs=${SystemClock.elapsedRealtime() - started} availableMiB=${info.availMem / MEBIBYTE}")
        // The standard E2B mobile package maps embeddings and loads multimedia towers on demand.
        // Its disk size is not a text-only resident-memory estimate. Keep OS headroom.
        val estimatedPeak = if (recognized) {
            1_733_000_000L + info.threshold
        } else {
            max(file.length() * MODEL_MEMORY_MULTIPLIER, ONE_GIB)
        }
        if (info.lowMemory || info.availMem <= estimatedPeak) {
            throw InsufficientMemoryException(
                availableMb = info.availMem / MEBIBYTE,
                requiredMb = estimatedPeak / MEBIBYTE
            )
        }
    }

    private fun modelCacheDirectory(file: File): File {
        // The inode survives validation's atomic rename, but changes on model replacement.
        val inode = runCatching { Os.stat(file.absolutePath).st_ino }.getOrDefault(0L)
        val directory = File(
            context.cacheDir,
            "planner-engine-${file.length()}-${file.lastModified()}-$inode-" +
                "cpu-$modelContextTokens"
        )
        require(directory.isDirectory || directory.mkdirs()) {
            "The local inference cache cannot be created"
        }
        return directory
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        const val MODEL_CONTEXT_TOKENS = 1024
        private const val MODEL_MEMORY_MULTIPLIER = 2L
        private const val MEBIBYTE = 1024L * 1024L
        private const val ONE_GIB = 1024L * MEBIBYTE
    }
}
