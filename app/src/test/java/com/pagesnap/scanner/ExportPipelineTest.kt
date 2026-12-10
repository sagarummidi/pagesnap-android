package com.pagesnap.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pagesnap.scanner.core.common.AppError
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.data.db.ScannerDatabase
import com.pagesnap.scanner.core.data.model.ExportFormat
import com.pagesnap.scanner.core.data.model.ExportStatus
import com.pagesnap.scanner.core.data.model.OcrBlock
import com.pagesnap.scanner.core.data.repository.RoomDocumentRepository
import com.pagesnap.scanner.core.export.DocumentExportManager
import com.pagesnap.scanner.core.export.ExportOptions
import com.pagesnap.scanner.core.export.PaperSize
import com.pagesnap.scanner.core.ocr.DocumentBlockType
import com.pagesnap.scanner.core.storage.FileSystemPageStorage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExportPipelineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: ScannerDatabase
    private lateinit var storage: FileSystemPageStorage
    private lateinit var repo: RoomDocumentRepository
    private lateinit var exportManager: DocumentExportManager

    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
    }

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, ScannerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        storage = FileSystemPageStorage(tempFolder.root, testDispatchers)
        repo = RoomDocumentRepository(
            documentDao = db.documentDao(),
            pageDao = db.pageDao(),
            ocrBlockDao = db.ocrBlockDao(),
            exportDao = db.exportDao(),
            storage = storage,
            dispatchers = testDispatchers
        )
        exportManager = DocumentExportManager(tempFolder.root, repo, storage, testDispatchers)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun samplePageJpeg(tint: Int): ByteArray {
        val bmp = Bitmap.createBitmap(300, 420, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(tint)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 88, baos)
        bmp.recycle()
        return baos.toByteArray()
    }

    @Test
    fun exportsAndValidatesSearchablePdfDocxMarkdownAndTxt() = runTest {
        val doc = repo.createDraftDocument("Quantum Mechanics Notes")
        val p1 = repo.importOriginalPage(doc.id, ByteArrayInputStream(samplePageJpeg(Color.rgb(245, 245, 240))))
        val p2 = repo.importOriginalPage(doc.id, ByteArrayInputStream(samplePageJpeg(Color.rgb(240, 244, 248))))

        repo.replaceOcrBlocks(
            p1.id,
            listOf(
                OcrBlock("b1", p1.id, "Wave Function", DocumentBlockType.HEADING.name, "0.10,0.08,0.80,0.14", 0.95f, 0),
                OcrBlock("b2", p1.id, "Schrodinger equation governs quantum state evolution.", DocumentBlockType.PARAGRAPH.name, "0.10,0.20,0.90,0.32", 0.91f, 1)
            )
        )

        // 1. Searchable PDF (2 pages with embedded invisible OCR text layer)
        val pdfOut = exportManager.exportDocument(
            doc.id,
            ExportOptions(format = ExportFormat.PDF_SEARCHABLE, paperSize = PaperSize.A4, includePageNumbers = true)
        )
        assertEquals(ExportStatus.VALIDATED, pdfOut.record.status)
        assertEquals(2, pdfOut.pageCountIncluded)
        assertTrue(pdfOut.hasSearchableTextLayer)
        val pdfBytes = String(File(pdfOut.record.filePath).readBytes(), StandardCharsets.ISO_8859_1)
        assertTrue(pdfBytes.startsWith("%PDF-1.4"))
        assertTrue(pdfBytes.contains("/Count 2"))
        assertTrue(pdfBytes.contains("3 Tr"))
        assertTrue(pdfBytes.contains("Wave Function"))

        // 2. Page-range Image PDF (page 2 only)
        val rangeOut = exportManager.exportDocument(
            doc.id,
            ExportOptions(format = ExportFormat.PDF_IMAGE, pageRangeText = "2")
        )
        assertEquals(1, rangeOut.pageCountIncluded)
        val rangeBytes = String(File(rangeOut.record.filePath).readBytes(), StandardCharsets.ISO_8859_1)
        assertTrue(rangeBytes.contains("/Count 1"))

        // 3. Original-layout DOCX (valid OOXML zip with both embedded pages)
        val docxOut = exportManager.exportDocument(
            doc.id,
            ExportOptions(format = ExportFormat.DOCX_ORIGINAL_LAYOUT, paperSize = PaperSize.LETTER)
        )
        assertEquals(ExportStatus.VALIDATED, docxOut.record.status)
        ZipFile(File(docxOut.record.filePath)).use { zip ->
            assertTrue(zip.getEntry("word/document.xml") != null)
            assertTrue(zip.getEntry("word/media/page_1.jpg") != null)
            assertTrue(zip.getEntry("word/media/page_2.jpg") != null)
        }

        // 4. Markdown & Plain Text
        val mdOut = exportManager.exportDocument(doc.id, ExportOptions(format = ExportFormat.MARKDOWN))
        val mdText = File(mdOut.record.filePath).readText(StandardCharsets.UTF_8)
        assertTrue(mdText.contains("## Wave Function"))

        val txtOut = exportManager.exportDocument(doc.id, ExportOptions(format = ExportFormat.TXT))
        val txtText = File(txtOut.record.filePath).readText(StandardCharsets.UTF_8)
        assertTrue(txtText.contains("Schrodinger equation"))
    }

    @Test
    fun lowStorageExportFailsSafelyWithoutDeletingSourcePages() = runTest {
        val doc = repo.createDraftDocument("Important Book")
        val p1 = repo.importOriginalPage(doc.id, ByteArrayInputStream(samplePageJpeg(Color.WHITE)))

        val lowSpaceStorage = FileSystemPageStorage(
            rootDir = tempFolder.root,
            dispatchers = testDispatchers,
            freeSpaceProvider = { 1024L },
            minFreeBufferBytes = 20L * 1024L * 1024L
        )
        val failingManager = DocumentExportManager(tempFolder.root, repo, lowSpaceStorage, testDispatchers)

        var threw = false
        try {
            failingManager.exportDocument(doc.id, ExportOptions(format = ExportFormat.PDF_IMAGE))
        } catch (_: AppError.InsufficientStorage) {
            threw = true
        }
        assertTrue(threw)
        assertTrue("Original page must remain intact after failed export", File(p1.originalPath).exists())
        val exports = repo.observeExports(doc.id).first()
        assertTrue(exports.any { it.status == ExportStatus.FAILED_RETRYABLE })
    }
}
