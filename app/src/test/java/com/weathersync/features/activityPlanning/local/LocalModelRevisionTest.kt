package com.weathersync.features.activityPlanning.local

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertFailsWith

@RunWith(AndroidJUnit4::class)
class LocalModelRevisionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun failedImportDoesNotPublishANewModelRevision() = runTest {
        val working = ByteArray(96) { it.toByte() }
        val target = File(folder.root, "planner.litertlm").apply { writeBytes(working) }
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getNoBackupFilesDir() = folder.root
        }
        val store = LocalPlannerStore(context)
        val initialRevision = store.modelRevision()
        assertEquals(initialRevision, store.modelRevisions.value)
        val source = folder.newFile("broken-model.litertlm").apply { writeText("incomplete") }

        assertFailsWith<IllegalArgumentException> { store.importModel(Uri.fromFile(source)) }

        assertEquals(initialRevision, store.modelRevisions.value)
        assertEquals(initialRevision, store.modelRevision())
        assertArrayEquals(working, target.readBytes())
    }
}
