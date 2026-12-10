package com.pagesnap.scanner

import android.graphics.Bitmap
import com.pagesnap.scanner.core.common.AppError
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.storage.FileSystemPageStorage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FileSystemPageStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
    }

    private fun sampleJpegBytes(width: Int = 640, height: Int = 480): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 90, baos)
        bmp.recycle()
        return baos.toByteArray()
    }

    @Test
    fun saveOriginal_persistsAtomically_andRefusesOverwrite() = runTest {
        val storage = FileSystemPageStorage(tempFolder.root, testDispatchers)
        val jpg = sampleJpegBytes(640, 480)

        val result = storage.saveOriginal("doc-1", "page-1", ByteArrayInputStream(jpg))
        val savedFile = File(result.filePath)
        assertTrue(savedFile.exists())
        assertTrue(savedFile.length() > 0L)
        assertEquals(640, result.width)
        assertEquals(480, result.height)

        // Originals must be immutable
        var threwImmutable = false
        try {
            storage.saveOriginal("doc-1", "page-1", ByteArrayInputStream(jpg))
        } catch (e: AppError.OriginalImmutableConflict) {
            threwImmutable = true
        }
        assertTrue("Expected OriginalImmutableConflict on duplicate original write", threwImmutable)
    }

    @Test
    fun saveOriginal_rejectsEmptyStream() = runTest {
        val storage = FileSystemPageStorage(tempFolder.root, testDispatchers)
        var threwEmpty = false
        try {
            storage.saveOriginal("doc-1", "page-empty", ByteArrayInputStream(ByteArray(0)))
        } catch (e: AppError.EmptyOrCorruptImage) {
            threwEmpty = true
        }
        assertTrue(threwEmpty)
    }

    @Test
    fun saveOriginal_failsWhenFreeSpaceInsufficient() = runTest {
        val lowSpaceStorage = FileSystemPageStorage(
            rootDir = tempFolder.root,
            dispatchers = testDispatchers,
            freeSpaceProvider = { 1024L }, // 1 KB available
            minFreeBufferBytes = 20L * 1024L * 1024L
        )
        var threwInsufficient = false
        try {
            lowSpaceStorage.saveOriginal("doc-1", "page-low", ByteArrayInputStream(sampleJpegBytes()))
        } catch (e: AppError.InsufficientStorage) {
            threwInsufficient = true
        }
        assertTrue(threwInsufficient)
    }

    @Test
    fun generateThumbnail_andCleanUnusedTempFiles() = runTest {
        val storage = FileSystemPageStorage(tempFolder.root, testDispatchers)
        val saved = storage.saveOriginal("doc-2", "page-1", ByteArrayInputStream(sampleJpegBytes(800, 600)))
        val thumbPath = storage.generateThumbnail("doc-2", "page-1", saved.filePath, maxDimensionPx = 200)
        assertNotNull(thumbPath)
        assertTrue(File(thumbPath!!).exists())

        val tempDir = File(tempFolder.root, "temp").apply { mkdirs() }
        val activeTmp = File(tempDir, "active.tmp").apply { writeText("keep") }
        val staleTmp = File(tempDir, "stale.tmp").apply { writeText("remove") }

        val removed = storage.cleanUnusedTempFiles(activeTempFileNames = setOf("active.tmp"))
        assertEquals(1, removed)
        assertTrue(activeTmp.exists())
        assertFalse(staleTmp.exists())

        storage.deleteDocumentFiles("doc-2")
        assertFalse(File(saved.filePath).exists())
    }
}
