package com.weathersync.features.activityPlanning.local

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ModelImportTest {
    @get:Rule val folder = TemporaryFolder()
    private val working = "previous working model".toByteArray()
    private fun installedFile() = File(folder.root, "planner.litertlm").apply { writeBytes(working) }
    private fun candidate(headerEnd: Long = 64) = ByteBuffer.allocate(96).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("LITERTLM".toByteArray(Charsets.US_ASCII))
        putLong(24, headerEnd)
    }.array()

    @Test fun brokenFilesDoNotReachTheEngineOrReplaceInstalledModel() = runTest {
        val target = installedFile()
        val invalidFiles = listOf("LITERTLM".toByteArray(), ByteArray(96), candidate(-1), candidate(300))
        for (invalid in invalidFiles) {
            val failure = runCatching {
                installLocalModel(invalid.inputStream(), target) { error("Malformed container reached the engine") }
            }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
            assertArrayEquals(working, target.readBytes())
            assertEquals(listOf(target.name), folder.root.list()!!.toList())
        }
    }

    @Test fun validContainerRejectedByRuntimeKeepsWorkingModel() = runTest {
        val target = installedFile()
        val unsupported = IllegalStateException("Unsupported model")
        val failure = runCatching {
            installLocalModel(candidate().inputStream(), target) { throw unsupported }
        }.exceptionOrNull()
        assertEquals(unsupported, failure)
        assertArrayEquals(working, target.readBytes())
        assertEquals(listOf(target.name), folder.root.list()!!.toList())
    }

    @Test fun cancelledValidationLeavesWorkingModel() = runTest {
        val target = installedFile()
        val failure = runCatching {
            installLocalModel(candidate().inputStream(), target) { throw CancellationException() }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertArrayEquals(working, target.readBytes())
        assertEquals(listOf(target.name), folder.root.list()!!.toList())
    }

    @Test fun validatedCandidateReplacesModelOnlyAfterRuntimeCheck() = runTest {
        val target = installedFile()
        val data = candidate()
        var checked = false
        installLocalModel(data.inputStream(), target) { staged ->
            assertArrayEquals(data, staged.readBytes())
            assertArrayEquals(working, target.readBytes())
            checked = true
        }
        assertTrue(checked)
        assertArrayEquals(data, target.readBytes())
        assertEquals(listOf(target.name), folder.root.list()!!.toList())
    }
}
