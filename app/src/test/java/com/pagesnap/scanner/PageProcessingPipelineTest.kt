package com.pagesnap.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.common.ProcessingStage
import com.pagesnap.scanner.core.data.db.ScannerDatabase
import com.pagesnap.scanner.core.data.model.EnhancementProfile
import com.pagesnap.scanner.core.data.repository.RoomDocumentRepository
import com.pagesnap.scanner.core.storage.FileSystemPageStorage
import com.pagesnap.scanner.core.vision.NormPoint
import com.pagesnap.scanner.core.vision.PageProcessingPipeline
import com.pagesnap.scanner.core.vision.PageQuad
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
class PageProcessingPipelineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: ScannerDatabase
    private lateinit var repo: RoomDocumentRepository
    private lateinit var pipeline: PageProcessingPipeline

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
        pipeline = PageProcessingPipeline(repo, storage, testDispatchers)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun samplePageJpeg(): ByteArray {
        val bmp = Bitmap.createBitmap(320, 400, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(240, 238, 232))
        for (y in 80..320 step 16) {
            for (x in 40..280) {
                bmp.setPixel(x, y, Color.rgb(30, 30, 30))
            }
        }
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 92, baos)
        bmp.recycle()
        return baos.toByteArray()
    }

    @Test
    fun processPage_preservesImmutableOriginal_switchesProfile_andResetsCleanly() = runTest {
        val doc = repo.createDraftDocument("Textbook Scan")
        val quad = PageQuad(
            NormPoint(0.05f, 0.05f),
            NormPoint(0.95f, 0.05f),
            NormPoint(0.95f, 0.95f),
            NormPoint(0.05f, 0.95f)
        )
        val page = repo.importOriginalPage(
            documentId = doc.id,
            inputStream = ByteArrayInputStream(samplePageJpeg()),
            cornersNormalized = quad.serializeNormalized()
        )
        val originalFile = File(page.originalPath)
        val originalBytesBefore = originalFile.readBytes()

        // Run B&W processing
        val processed = pipeline.processPage(page.id, profile = EnhancementProfile.BLACK_AND_WHITE)
        assertEquals(ProcessingStage.PROCESSED, processed.processingStatus)
        assertEquals(EnhancementProfile.BLACK_AND_WHITE, processed.enhancementProfile)
        assertNotNull(processed.processedPath)
        assertTrue(File(processed.processedPath!!).exists())

        // Original file MUST remain byte-for-byte identical
        assertArrayEquals(originalBytesBefore, originalFile.readBytes())

        // Reset to original deletes processed master and restores clean state
        val reset = pipeline.resetToOriginal(page.id)
        assertNull(reset.processedPath)
        assertEquals(EnhancementProfile.ORIGINAL_COLOR, reset.enhancementProfile)
        assertArrayEquals(originalBytesBefore, originalFile.readBytes())
    }
}
