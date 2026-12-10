package com.pagesnap.scanner

import android.content.Context
import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.common.ProcessingStage
import com.pagesnap.scanner.core.data.db.ScannerDatabase
import com.pagesnap.scanner.core.data.repository.RoomDocumentRepository
import com.pagesnap.scanner.core.storage.FileSystemPageStorage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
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
class RoomDocumentRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: ScannerDatabase
    private lateinit var storage: FileSystemPageStorage
    private lateinit var repo: RoomDocumentRepository
    private val dbName = "test_pagesnap_restart.db"

    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
        storage = FileSystemPageStorage(tempFolder.root, testDispatchers)
        db = openDb()
        repo = createRepo(db)
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(dbName)
    }

    private fun openDb(): ScannerDatabase =
        Room.databaseBuilder(context, ScannerDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()

    private fun createRepo(database: ScannerDatabase) = RoomDocumentRepository(
        documentDao = database.documentDao(),
        pageDao = database.pageDao(),
        ocrBlockDao = database.ocrBlockDao(),
        exportDao = database.exportDao(),
        storage = storage,
        dispatchers = testDispatchers
    )

    private fun sampleJpegBytes(): ByteArray {
        val bmp = Bitmap.createBitmap(400, 600, Bitmap.Config.ARGB_8888)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 88, baos)
        bmp.recycle()
        return baos.toByteArray()
    }

    @Test
    fun createRenameImportAndSurviveRestart() = runTest {
        val draft = repo.createDraftDocument("Physics Chapter 1")
        repo.renameDocument(draft.id, "Optics Notes")

        val imported = repo.importOriginalPage(draft.id, ByteArrayInputStream(sampleJpegBytes()))
        assertEquals(0, imported.pageIndex)
        assertTrue(File(imported.originalPath).exists())
        assertNotNull(imported.thumbnailPath)
        assertTrue(File(imported.thumbnailPath!!).exists())

        // Simulate app restart by closing and reopening the file-backed Room database
        db.close()
        db = openDb()
        repo = createRepo(db)

        val reopenedDoc = repo.getDocument(draft.id)
        assertNotNull(reopenedDoc)
        assertEquals("Optics Notes", reopenedDoc!!.title)
        assertEquals(1, reopenedDoc.pageCount)
        assertEquals(ProcessingStage.CAPTURED, reopenedDoc.status)

        val reopenedPages = repo.observePages(draft.id).first()
        assertEquals(1, reopenedPages.size)
        assertEquals(imported.originalPath, reopenedPages.first().originalPath)
        assertTrue(File(reopenedPages.first().originalPath).exists())
    }

    @Test
    fun deleteDocumentRemovesDbRowsAndFiles() = runTest {
        val draft = repo.createDraftDocument("Temp Book")
        val page = repo.importOriginalPage(draft.id, ByteArrayInputStream(sampleJpegBytes()))
        val originalFile = File(page.originalPath)
        assertTrue(originalFile.exists())

        repo.deleteDocument(draft.id)

        assertNull(repo.getDocument(draft.id))
        assertTrue(repo.observePages(draft.id).first().isEmpty())
        assertFalse(originalFile.exists())
    }
}
