package com.weathersync.features.activityPlanning.local

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption

private val MODEL_MAGIC = "LITERTLM".toByteArray(Charsets.US_ASCII)
internal const val MODEL_PREFIX_SIZE = 32

internal suspend fun installLocalModel(source: InputStream, target: File, validate: suspend (File) -> Unit) {
    val candidate = File.createTempFile("planner-import-", ".litertlm", target.parentFile)
    try {
        val context = currentCoroutineContext()
        val buffer = ByteArray(64 * 1024)
        candidate.outputStream().use { output ->
            while (true) {
                context.ensureActive()
                val count = source.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
            }
        }
        val length = candidate.length()
        require(length > MODEL_PREFIX_SIZE) { "The selected model is incomplete" }
        DataInputStream(candidate.inputStream()).use { input ->
            val prefix = ByteArray(MODEL_PREFIX_SIZE)
            input.readFully(prefix)
            require(MODEL_MAGIC.indices.all { prefix[it] == MODEL_MAGIC[it] }) {
                "The selected file is not a LiteRT-LM model"
            }
            val headerEnd = ByteBuffer.wrap(prefix).order(ByteOrder.LITTLE_ENDIAN).getLong(24)
            require(headerEnd > MODEL_PREFIX_SIZE && headerEnd < length) { "Invalid LiteRT-LM header size" }
        }
        context.ensureActive()
        validate(candidate)
        context.ensureActive()
        Files.move(candidate.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        candidate.delete()
    }
}
