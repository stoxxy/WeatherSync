package com.weathersync.features.activityPlanning.local

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

class ModelImportTest {
    @get:Rule val folder = TemporaryFolder()
    private val working = "previous working model".toByteArray()
    private fun installedFile() = File(folder.root, "planner.litertlm").apply { writeBytes(working) }
    private fun candidate(headerEnd: Long = 64) = ByteBuffer.allocate(96).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("LITERTLM".toByteArray(Charsets.US_ASCII))
        putLong(24, headerEnd)
    }.array()

    private fun verified(file: File, data: ByteArray, stamp: (File) -> String?) =
        VerifiedModelFile(file, data.size.toLong(),
            MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) },
            stamp)

    @Test fun importAndColdStartReuseOnlyTheInstalledFilesReceipt() = runTest {
        val target = installedFile()
        val data = candidate()
        var stampReads = 0
        val stamp: (File) -> String? = {
            stampReads++
            Files.readAttributes(it.toPath(), BasicFileAttributes::class.java).fileKey()?.toString()
        }
        verified(target, data, stamp).install(data.inputStream()) { _, recognized ->
            assertTrue(recognized)
            assertEquals(0, stampReads)
            assertArrayEquals(working, target.readBytes())
        }
        stampReads = 0
        assertTrue(verified(target, data, stamp).isRecognized())
        assertEquals(1, stampReads) // A full read checks identity both before and after the hash.

        val other = folder.newFile("different.litertlm")
        other.writeBytes(candidate(80))
        assertTrue(other.setLastModified(target.lastModified()))
        Files.move(other.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        assertFalse(verified(target, data, stamp).isRecognized())
    }

    @Test fun legacyFileRehashesOnceAndRejectedReplacementPreservesReceipt() = runTest {
        val target = installedFile()
        val data = candidate()
        target.writeBytes(data)
        val model = verified(target, data) { "installed" }
        val receipt = File(folder.root, "${target.name}.verified")
        assertTrue(model.isRecognized())
        val metadata = receipt.readText()
        receipt.writeText("interrupted")
        assertTrue(model.isRecognized())
        assertEquals(metadata, receipt.readText())
        val failure = runCatching {
            model.install(candidate(80).inputStream()) { _, recognized ->
                assertFalse(recognized)
                throw IllegalStateException("Unsupported model")
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(metadata, receipt.readText())
        assertArrayEquals(data, target.readBytes())
        model.install(candidate(80).inputStream()) { _, recognized -> assertFalse(recognized) }
        assertFalse(receipt.exists())
        assertFalse(model.isRecognized())
    }

    @Test fun noStableIdentityRequiresHashForEveryUse() = runTest {
        val target = installedFile()
        val data = candidate()
        val model = verified(target, data) { null }
        target.writeBytes(data)
        assertTrue(model.isRecognized())
        assertEquals(listOf(target.name), folder.root.list()!!.toList())
        target.writeBytes(candidate(80))
        assertFalse(model.isRecognized())
    }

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
