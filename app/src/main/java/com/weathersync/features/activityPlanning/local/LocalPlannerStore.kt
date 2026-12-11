package com.weathersync.features.activityPlanning.local

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.weathersync.features.activityPlanning.data.OpenMeteoForecast
import com.weathersync.features.activityPlanning.data.Forecast
import com.weathersync.features.activityPlanning.data.hasAlignedColumns
import com.weathersync.features.activityPlanning.data.toForecast
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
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
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.max
import kotlin.math.roundToLong

private val SAVED_FORECAST_FRESH_FOR: Duration = Duration.ofHours(6)
private val SAVED_FORECAST_USABLE_FOR: Duration = Duration.ofHours(24)

@Serializable
internal data class SavedForecast(
    val data: OpenMeteoForecast,
    val locality: String,
    val zone: String,
    @Serializable(with = InstantAsStringSerializer::class)
    val fetchedAt: Instant,
    val days: Int,
    val owner: String? = null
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

internal data class InferenceMetrics(
    val totalMs: Long,
    val initializationMs: Long,
    val firstTokenMs: Long,
    val prefillTokenCount: Int,
    val prefillTokensPerSecond: Double,
    val decodeTokenCount: Int,
    val decodeTokensPerSecond: Double,
    val peakPssMb: Long
)

internal data class PlannerRecommendation(
    val hour: PlannerHour?,
    val metrics: InferenceMetrics? = null
)

internal enum class InferenceBackend { CPU, GPU }

internal class MissingLocalModel : Exception("Import a local model in Settings")

internal class InsufficientMemoryException(
    val availableMb: Long,
    val requiredMb: Long
) : Exception()

internal class LocalPlannerStore(private val context: Context) {
    private val lock = Mutex()
    private val forecastLock = Mutex()
    // Accessed only under the engine lock. The private model is replaced by atomic rename.
    private var checkedE2B: Pair<String, Boolean>? = null
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val modelFile = File(context.noBackupFilesDir, "planner.litertlm")
    private val forecastFile = File(context.noBackupFilesDir, "planner_forecast.json")
    private val _modelRevisions = MutableStateFlow(modelRevision())
    val modelRevisions = _modelRevisions.asStateFlow()

    fun modelRevision() = if (hasModel()) "${modelFile.length()}-${modelFile.lastModified()}" else ""

    fun hasModel(): Boolean = modelFile.isFile && modelFile.length() > MODEL_PREFIX_SIZE

    suspend fun importModel(uri: Uri): Unit = withContext(Dispatchers.IO) {
        lock.withLock {
            val source = requireNotNull(context.contentResolver.openInputStream(uri)) { "The selected model cannot be opened" }
            source.use {
                installLocalModel(source, modelFile) { candidate ->
                    runTextEngine(candidate) { engine ->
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
        }
    }

    suspend fun savedPlan(days: Int, owner: String?): Pair<String, Forecast>? {
        val saved = readForecast() ?: return null
        val zone = ZoneId.systemDefault()
        if (owner == null || saved.owner != owner || saved.zone != zone.id || saved.days > days) return null
        val now = LocalDateTime.now(zone)
        if (!saved.isUsable()) return null
        val parsed = saved.data.hourly.time.map { runCatching { LocalDateTime.parse(it) }.getOrNull() ?: return null }
        if (parsed.none { it >= now } || !saved.data.hourly.hasAlignedColumns()) return null
        val display = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).withLocale(java.util.Locale.getDefault())
        val data = saved.data.copy(locality = saved.locality)
        val label = "${saved.locality} · ${LocalDateTime.ofInstant(saved.fetchedAt, zone).format(display)}"
        return label to data.toForecast(saved.days)
    }

    suspend fun saveForecast(snapshot: SavedForecast) = withContext(Dispatchers.IO) {
        require(snapshot.data.hourly.hasAlignedColumns() && snapshot.data.hourly.time.all {
            runCatching { LocalDateTime.parse(it) }.isSuccess
        }) { "Incomplete forecast" }
        forecastLock.withLock {
            val temporary = File(context.noBackupFilesDir, "planner-forecast-${System.currentTimeMillis()}.tmp")
            temporary.writeText(json.encodeToString(snapshot))
            moveAtomically(temporary, forecastFile)
        }
    }

    @OptIn(ExperimentalApi::class)
    suspend fun recommend(
        activity: String,
        forecast: SavedForecast,
        profile: ActivityProfile,
        droneMaxWindKmh: Double,
        backend: InferenceBackend
    ): PlannerRecommendation = withContext(Dispatchers.Default) {
        lock.withLock {
            require(forecast.isUsable()) { "The forecast is older than 24 hours" }
            val now = LocalDateTime.now(ZoneId.of(forecast.zone))
            val input = PlannerInput.from(forecast.data, now, profile, droneMaxWindKmh)
            if (input.hours.isEmpty()) return@withLock PlannerRecommendation(null)
            require(hasModel()) { "Import a .litertlm model first" }
            requireMemoryHeadroom(modelFile)

            val startedAt = SystemClock.elapsedRealtime()
            var peakPssKb = Debug.getPss().toLong()
            val runtimeBackend = when (backend) {
                InferenceBackend.CPU -> Backend.CPU()
                InferenceBackend.GPU -> Backend.GPU()
            }
            ExperimentalFlags.enableBenchmark = true
            val engine = Engine(
                EngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = runtimeBackend,
                    maxNumTokens = MODEL_CONTEXT_TOKENS,
                    cacheDir = modelCacheDirectory(modelFile, backend).absolutePath
                )
            )
            try {
                val initializationStarted = SystemClock.elapsedRealtime()
                engine.initialize()
                val initializationMs = SystemClock.elapsedRealtime() - initializationStarted
                peakPssKb = max(peakPssKb, Debug.getPss().toLong())

                engine.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of(
                            "Choose the safest suitable row for A. Reply only with i or NONE."
                        ),
                        samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                        maxOutputToken = 8,
                        thinkingConfig = ThinkingConfig(enableThinking = false),
                        enableResponseFormat = true
                    )
                ).use { conversation ->
                    val allowedOutput = (1..input.hours.size).joinToString("|", prefix = "NONE|")
                    val reply = conversation.sendMessage(
                        input.prompt(activity, now),
                        responseFormat = ResponseFormat.regex(allowedOutput)
                    ).toString()
                    peakPssKb = max(peakPssKb, Debug.getPss().toLong())
                    val benchmark = conversation.getBenchmarkInfo()
                    PlannerRecommendation(
                        hour = input.selectedHour(reply),
                        metrics = InferenceMetrics(
                            totalMs = SystemClock.elapsedRealtime() - startedAt,
                            initializationMs = initializationMs,
                            firstTokenMs = (benchmark.timeToFirstTokenInSecond * 1000).roundToLong(),
                            prefillTokenCount = benchmark.lastPrefillTokenCount,
                            prefillTokensPerSecond = benchmark.lastPrefillTokensPerSecond,
                            decodeTokenCount = benchmark.lastDecodeTokenCount,
                            decodeTokensPerSecond = benchmark.lastDecodeTokensPerSecond,
                            peakPssMb = peakPssKb / 1024
                        )
                    )
                }
            } finally {
                if (engine.isInitialized()) engine.close()
            }
        }
    }

    suspend fun <T> withTextEngine(block: suspend (Engine) -> T): T = withContext(Dispatchers.Default) {
        lock.withLock {
            if (!hasModel()) throw MissingLocalModel()
            runTextEngine(modelFile, block)
        }
    }

    @OptIn(ExperimentalApi::class)
    private suspend fun <T> runTextEngine(file: File, block: suspend (Engine) -> T): T {
        requireMemoryHeadroom(file)
        return try {
            ExperimentalFlags.enableBenchmark = com.weathersync.BuildConfig.DEBUG
            val started = SystemClock.elapsedRealtime()
            val engine = Engine(EngineConfig(
                modelPath = file.absolutePath,
                backend = Backend.CPU(),
                maxNumTokens = MODEL_CONTEXT_TOKENS,
                cacheDir = modelCacheDirectory(file, InferenceBackend.CPU).absolutePath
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

    private fun requireMemoryHeadroom(file: File) {
        val manager = context.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        // The standard E2B mobile package maps embeddings and loads multimedia towers on demand.
        // Its disk size is not a text-only resident-memory estimate. Keep OS headroom.
        val estimatedPeak = if (isKnownE2B(file)) {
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

    private fun isKnownE2B(file: File): Boolean {
        if (file.length() != 2_588_147_712L) return false
        val signature = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
        checkedE2B?.takeIf { it.first == signature }?.let { return it.second }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        val known = hash == "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"
        checkedE2B = signature to known
        return known
    }

    private fun modelCacheDirectory(file: File, backend: InferenceBackend): File {
        val directory = File(
            context.cacheDir,
            "planner-engine-${file.length()}-${file.lastModified()}-" +
                "${backend.name.lowercase()}-$MODEL_CONTEXT_TOKENS"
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

    private companion object {
        const val MODEL_CONTEXT_TOKENS = 1024
        const val MODEL_MEMORY_MULTIPLIER = 2L
        const val MEBIBYTE = 1024L * 1024L
        const val ONE_GIB = 1024L * MEBIBYTE
    }
}
