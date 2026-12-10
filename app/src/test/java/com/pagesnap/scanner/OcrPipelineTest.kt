package com.pagesnap.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.common.ProcessingStage
import com.pagesnap.scanner.core.data.db.ScannerDatabase
import com.pagesnap.scanner.core.data.repository.RoomDocumentRepository
import com.pagesnap.scanner.core.ocr.DocumentBlockType
import com.pagesnap.scanner.core.ocr.OcrEngine
import com.pagesnap.scanner.core.ocr.OcrPipeline
import com.pagesnap.scanner.core.ocr.OcrResult
import com.pagesnap.scanner.core.ocr.RecognizedBlock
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OcrPipelineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: ScannerDatabase
    private lateinit var repo: RoomDocumentRepository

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
        val storage = FileSystemPageStorage(tempFolder.root, testDispatchers)
        repo = RoomDocumentRepository(
            documentDao = db.documentDao(),
            pageDao = db.pageDao(),
            ocrBlockDao = db.ocrBlockDao(),
            exportDao = db.exportDao(),
            storage = storage,
            dispatchers = testDispatchers
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun sampleJpeg(): ByteArray {
        val bmp = Bitmap.createBitmap(200, 260, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, baos)
        bmp.recycle()
        return baos.toByteArray()
    }

    @Test
    fun ocrPersistsBlocks_retriesAfterFailure_searchesLocally_andReordersPages() = runTest {
        var shouldFailOnce = true
        val fakeEngine = object : OcrEngine {
            override suspend fun recognize(imagePath: String, languageOptions: List<String>): OcrResult {
                if (shouldFailOnce) {
                    shouldFailOnce = false
                    throw IllegalStateException("Simulated transient OCR failure")
                }
                return OcrResult(
                    blocks = listOf(
                        RecognizedBlock(
                            text = "Maxwell Equations",
                            blockType = DocumentBlockType.HEADING,
                            boundingBoxNormalized = "0.1000,0.0800,0.8500,0.1400",
                            confidence = 0.94f,
                            readingOrder = 0,
                            isLowConfidence = false
                        ),
                        RecognizedBlock(
                            text = "Gauss law describes electric flux through a closed surface.",
                            blockType = DocumentBlockType.PARAGRAPH,
                            boundingBoxNormalized = "0.1000,0.2000,0.9000,0.3200",
                            confidence = 0.58f,
                            readingOrder = 1,
                            isLowConfidence = true
                        )
                    ),
                    averageConfidence = 0.76f,
                    lowConfidenceCount = 1,
                    engineName = "fake-test-ocr"
                )
            }
        }

        val pipeline = OcrPipeline(fakeEngine, repo, testDispatchers)
        val doc = repo.createDraftDocument("Electromagnetism")
        val p1 = repo.importOriginalPage(doc.id, ByteArrayInputStream(sampleJpeg()))
        val p2 = repo.importOriginalPage(doc.id, ByteArrayInputStream(sampleJpeg()))

        // First OCR attempt fails -> page enters FAILED_RETRYABLE, original remains intact
        var threw = false
        try {
            pipeline.recognizePage(p1.id)
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals(ProcessingStage.FAILED_RETRYABLE, repo.getPage(p1.id)!!.processingStatus)
        assertTrue(File(p1.originalPath).exists())

        // Retry OCR succeeds cleanly
        val res = pipeline.recognizePage(p1.id)
        assertEquals(2, res.blocks.size)
        assertEquals(1, res.lowConfidenceCount)
        assertEquals(ProcessingStage.OCR_COMPLETE, repo.getPage(p1.id)!!.processingStatus)

        // Local search finds document by recognized OCR word
        val matches = repo.searchDocumentIdsByOcrText("electric flux")
        assertEquals(listOf(doc.id), matches)

        // Reorder pages updates document sequence
        repo.reorderPages(doc.id, listOf(p2.id, p1.id))
        val ordered = repo.observePages(doc.id).first()
        assertEquals(listOf(p2.id, p1.id), ordered.map { it.id })
        assertEquals(listOf(0, 1), ordered.map { it.pageIndex })
    }
}
