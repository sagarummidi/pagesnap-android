package com.pagesnap.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.common.ExifBitmapDecoder
import com.pagesnap.scanner.core.common.ProcessingStage
import com.pagesnap.scanner.core.data.db.ScannerDatabase
import com.pagesnap.scanner.core.data.model.EnhancementProfile
import com.pagesnap.scanner.core.data.model.ExportFormat
import com.pagesnap.scanner.core.data.model.ExportStatus
import com.pagesnap.scanner.core.data.model.OcrBlock
import com.pagesnap.scanner.core.data.model.ReadingDirection
import com.pagesnap.scanner.core.data.repository.RoomDocumentRepository
import com.pagesnap.scanner.core.export.CompressionPreset
import com.pagesnap.scanner.core.export.DocumentExportManager
import com.pagesnap.scanner.core.storage.DocumentImportHelper
import com.pagesnap.scanner.core.export.ExportOptions
import com.pagesnap.scanner.core.export.PaperSize
import com.pagesnap.scanner.core.ocr.DocumentBlockType
import com.pagesnap.scanner.core.storage.FileSystemPageStorage
import com.pagesnap.scanner.core.export.WatermarkRenderer
import com.pagesnap.scanner.core.vision.IdCardComposer
import com.pagesnap.scanner.core.vision.NormPoint
import com.pagesnap.scanner.core.vision.PageEdgeRefiner
import com.pagesnap.scanner.core.vision.PageProcessingPipeline
import com.pagesnap.scanner.core.vision.PageQuad
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import java.nio.charset.StandardCharsets
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EndToEndFeatureAuditTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: ScannerDatabase
    private lateinit var storage: FileSystemPageStorage
    private lateinit var repo: RoomDocumentRepository
    private lateinit var pipeline: PageProcessingPipeline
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
        pipeline = PageProcessingPipeline(repo, storage, testDispatchers)
        exportManager = DocumentExportManager(tempFolder.root, repo, storage, testDispatchers)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun createExifRotated90JpegBytes(rawW: Int = 480, rawH: Int = 320): ByteArray {
        val tmp = tempFolder.newFile("exif90_${System.nanoTime()}.jpg")
        val bmp = Bitmap.createBitmap(rawW, rawH, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(242, 240, 234))
        for (y in 40 until rawH - 40 step 18) {
            for (x in 50 until rawW - 50) {
                bmp.setPixel(x, y, Color.rgb(35, 35, 35))
            }
        }
        tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        bmp.recycle()

        val exif = ExifInterface(tmp.absolutePath)
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
        exif.saveAttributes()
        return tmp.readBytes()
    }

    @Test
    fun exifRotatedCameraPhoto_isDecodedThumbnailProcessedAndExportedUpright() = runTest {
        val exifBytes = createExifRotated90JpegBytes(rawW = 480, rawH = 320)
        val doc = repo.createDraftDocument("EXIF Audit")
        val page = repo.importOriginalPage(
            documentId = doc.id,
            inputStream = ByteArrayInputStream(exifBytes),
            cornersNormalized = PageQuad.fullFrame().serializeNormalized()
        )

        // 1. ExifBitmapDecoder must decode portrait (320x480)
        val decoded = ExifBitmapDecoder.decodeUprightBounded(File(page.originalPath), maxLongSide = 1024)
        assertNotNull(decoded)
        assertTrue("Expected portrait height > width, got ${decoded!!.width}x${decoded.height}", decoded.height > decoded.width)
        decoded.recycle()

        // 2. Thumbnail generated from EXIF-rotated original must also be portrait
        assertNotNull(page.thumbnailPath)
        val thumbBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(page.thumbnailPath!!, thumbBounds)
        assertTrue(
            "Expected portrait thumbnail, got ${thumbBounds.outWidth}x${thumbBounds.outHeight}",
            thumbBounds.outHeight > thumbBounds.outWidth
        )

        // 3. Unprocessed EXIF original exports cleanly to PDF and DOCX
        val pdfOut = exportManager.exportDocument(
            doc.id,
            ExportOptions(format = ExportFormat.PDF_IMAGE, paperSize = PaperSize.FIT_TO_PAGE)
        )
        assertEquals(ExportStatus.VALIDATED, pdfOut.record.status)

        val docxOut = exportManager.exportDocument(
            doc.id,
            ExportOptions(format = ExportFormat.DOCX_ORIGINAL_LAYOUT, paperSize = PaperSize.A4)
        )
        assertEquals(ExportStatus.VALIDATED, docxOut.record.status)

        // 4. Processing produces upright portrait master
        val processed = pipeline.processPage(page.id, skipAutoRedetect = true)
        assertEquals(ProcessingStage.PROCESSED, processed.processingStatus)
        assertTrue("Expected processed height > width, got ${processed.width}x${processed.height}", processed.height > processed.width)
    }

    @Test
    fun persistentRotationDegrees_persistsInRoomAndResetsCleanly() = runTest {
        val bmp = Bitmap.createBitmap(300, 420, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(245, 244, 240))
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 92, baos)
        bmp.recycle()
        val origBytes = baos.toByteArray()

        val doc = repo.createDraftDocument("Rotation Persistence")
        val page = repo.importOriginalPage(
            documentId = doc.id,
            inputStream = ByteArrayInputStream(origBytes),
            cornersNormalized = PageQuad.fullFrame().serializeNormalized()
        )
        val originalFileBytes = File(page.originalPath).readBytes()

        val rot90 = pipeline.processPage(page.id, extraRotationDegrees = 90, skipAutoRedetect = true)
        assertEquals(90, rot90.rotationDegrees)
        assertTrue("Expected landscape after 90 deg rotation, got ${rot90.width}x${rot90.height}", rot90.width > rot90.height)

        val reloaded = repo.getPage(page.id)
        assertEquals(90, reloaded?.rotationDegrees)

        val rot180 = pipeline.processPage(page.id, extraRotationDegrees = 180, skipAutoRedetect = true)
        assertEquals(180, rot180.rotationDegrees)
        assertTrue("Expected portrait after 180 deg rotation, got ${rot180.width}x${rot180.height}", rot180.height > rot180.width)

        val reset = pipeline.resetToOriginal(page.id)
        assertEquals(0, reset.rotationDegrees)
        assertNull(reset.processedPath)
        assertArrayEquals(originalFileBytes, File(page.originalPath).readBytes())
    }

    @Test
    fun splitSpreadPage_splitsLtrAndRtlAroundSpineShadow() = runTest {
        // Create 640x400 2-page spread with dark vertical spine shadow at x = 326
        val spreadBmp = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888)
        for (y in 0 until 400) {
            for (x in 0 until 640) {
                val color = when {
                    abs(x - 326) <= 5 -> Color.rgb(65, 65, 65) // spine valley
                    x < 326 -> Color.rgb(245, 236, 220)        // warm left page
                    else -> Color.rgb(225, 236, 248)           // cool right page
                }
                spreadBmp.setPixel(x, y, color)
            }
        }
        val baos = ByteArrayOutputStream()
        spreadBmp.compress(Bitmap.CompressFormat.JPEG, 92, baos)
        spreadBmp.recycle()
        val spreadBytes = baos.toByteArray()

        // LTR test
        val ltrDoc = repo.createDraftDocument("LTR Book", readingDirection = ReadingDirection.LTR)
        val ltrPage = repo.importOriginalPage(
            documentId = ltrDoc.id,
            inputStream = ByteArrayInputStream(spreadBytes),
            isSpread = true,
            cornersNormalized = PageQuad.fullFrame().serializeNormalized()
        )
        val (firstLtr, secondLtr) = pipeline.splitSpreadPage(ltrPage.id)
        val ltrPages = repo.getPages(ltrDoc.id)
        assertEquals(2, ltrPages.size)
        assertEquals(firstLtr.id, ltrPages[0].id)
        assertEquals(secondLtr.id, ltrPages[1].id)
        assertFalse(ltrPages[0].isSpread)
        assertFalse(ltrPages[1].isSpread)
        assertEquals(ProcessingStage.PROCESSED, ltrPages[0].processingStatus)
        assertEquals(ProcessingStage.PROCESSED, ltrPages[1].processingStatus)

        // Verify left page (warm: R > B) is first in LTR
        val leftDecoded = BitmapFactory.decodeFile(ltrPages[0].processedPath!!)
        val leftPx = leftDecoded.getPixel(leftDecoded.width / 2, leftDecoded.height / 2)
        assertTrue("LTR first page should be warm left page", Color.red(leftPx) > Color.blue(leftPx))
        leftDecoded.recycle()

        // RTL test
        val rtlDoc = repo.createDraftDocument("RTL Manga", readingDirection = ReadingDirection.RTL)
        val rtlPage = repo.importOriginalPage(
            documentId = rtlDoc.id,
            inputStream = ByteArrayInputStream(spreadBytes),
            isSpread = true,
            cornersNormalized = PageQuad.fullFrame().serializeNormalized()
        )
        pipeline.splitSpreadPage(rtlPage.id)
        val rtlPages = repo.getPages(rtlDoc.id)
        assertEquals(2, rtlPages.size)
        val firstRtlDecoded = BitmapFactory.decodeFile(rtlPages[0].processedPath!!)
        val firstRtlPx = firstRtlDecoded.getPixel(firstRtlDecoded.width / 2, firstRtlDecoded.height / 2)
        assertTrue("RTL first page should be cool right page", Color.blue(firstRtlPx) > Color.red(firstRtlPx))
        firstRtlDecoded.recycle()
    }

    @Test
    fun pageEdgeRefiner_cueC_isolatesWhitePageOnPatternedDeskWithBorderGlare() {
        val w = 440
        val h = 600
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val px0 = (w * 0.16f).toInt()
        val px1 = (w * 0.84f).toInt()
        val py0 = (h * 0.14f).toInt()
        val py1 = (h * 0.86f).toInt()

        for (y in 0 until h) {
            for (x in 0 until w) {
                val color = if (x in px0..px1 && y in py0..py1) {
                    // White paper with subtle text lines
                    if (y % 28 in 0..2 && x in (px0 + 25)..(px1 - 25)) {
                        Color.rgb(45, 45, 48)
                    } else {
                        Color.rgb(246, 245, 242)
                    }
                } else if (x < 35 && y < 70) {
                    // Bright outer border glare lamp that could fool global threshold
                    Color.rgb(252, 252, 250)
                } else {
                    // Patterned warm wood desk
                    val grain = ((x * 3 + y) % 19) - 9
                    Color.rgb(
                        (165 + grain).coerceIn(0, 255),
                        (125 + grain).coerceIn(0, 255),
                        (88 + grain).coerceIn(0, 255)
                    )
                }
                bmp.setPixel(x, y, color)
            }
        }

        val detected = PageEdgeRefiner.detectAndRefineOnBitmap(bmp, isSpread = false, priorQuad = null)
        bmp.recycle()

        assertNotNull("Expected PageEdgeRefiner to detect white page on patterned desk", detected)
        val q = detected!!
        assertEquals(0.16f, q.topLeft.x, 0.05f)
        assertEquals(0.14f, q.topLeft.y, 0.05f)
        assertEquals(0.84f, q.bottomRight.x, 0.05f)
        assertEquals(0.86f, q.bottomRight.y, 0.05f)
    }

    @Test
    fun endToEndAllSixExports_multiLinePdfOcrAndTempCleanup() = runTest {
        val bmp = Bitmap.createBitmap(340, 460, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(248, 247, 244))
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 90, baos)
        bmp.recycle()

        val doc = repo.createDraftDocument("Complete Audit Pack")
        val page = repo.importOriginalPage(
            documentId = doc.id,
            inputStream = ByteArrayInputStream(baos.toByteArray()),
            cornersNormalized = PageQuad.fullFrame().serializeNormalized()
        )
        pipeline.processPage(page.id, profile = EnhancementProfile.BLACK_AND_WHITE, skipAutoRedetect = true)

        repo.replaceOcrBlocks(
            page.id,
            listOf(
                OcrBlock(
                    id = "blk1",
                    pageId = page.id,
                    text = "Line One Header\nLine Two Body\nLine Three Footer",
                    blockType = DocumentBlockType.PARAGRAPH.name,
                    boundingBox = "0.10,0.15,0.88,0.45",
                    confidence = 0.94f,
                    readingOrder = 0
                )
            )
        )

        val formats = listOf(
            ExportFormat.PDF_SEARCHABLE,
            ExportFormat.PDF_IMAGE,
            ExportFormat.DOCX_ORIGINAL_LAYOUT,
            ExportFormat.MARKDOWN,
            ExportFormat.TXT,
            ExportFormat.IMAGES_JPG
        )
        for (fmt in formats) {
            val out = exportManager.exportDocument(doc.id, ExportOptions(format = fmt, paperSize = PaperSize.A4))
            assertEquals("Format $fmt failed validation", ExportStatus.VALIDATED, out.record.status)
            assertTrue("Format $fmt output missing", File(out.record.filePath).length() > 0L)

            if (fmt == ExportFormat.PDF_SEARCHABLE) {
                val pdfText = String(File(out.record.filePath).readBytes(), StandardCharsets.ISO_8859_1)
                assertTrue("Missing Line One in PDF", pdfText.contains("(Line One Header) Tj"))
                assertTrue("Missing Line Two in PDF", pdfText.contains("(Line Two Body) Tj"))
                assertTrue("Missing Line Three in PDF", pdfText.contains("(Line Three Footer) Tj"))
            }
        }

        // Verify temp cleanup removes junk temp files without touching originals
        val tempFile = File(File(tempFolder.root, "temp").apply { mkdirs() }, "stale_junk.tmp")
        tempFile.writeText("stale")
        assertTrue(tempFile.exists())
        storage.cleanUnusedTempFiles()
        assertFalse("Temp file should be deleted by cleanUnusedTempFiles", tempFile.exists())
        assertTrue("Original page must remain intact", File(page.originalPath).exists())
    }

    @Test
    fun roomMigration1To2_addsRotationDegreesColumnSafely() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_audit_${System.nanoTime()}.db"
        val factory = FrameworkSQLiteOpenHelperFactory()
        val helper = factory.create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `pages` (
                                `id` TEXT NOT NULL,
                                `documentId` TEXT NOT NULL,
                                `pageIndex` INTEGER NOT NULL,
                                `originalPath` TEXT NOT NULL,
                                `processedPath` TEXT,
                                `thumbnailPath` TEXT,
                                `width` INTEGER NOT NULL,
                                `height` INTEGER NOT NULL,
                                `isSpread` INTEGER NOT NULL,
                                `cornersNormalized` TEXT,
                                `enhancementProfile` TEXT NOT NULL,
                                `processingStatus` TEXT NOT NULL,
                                `qualityFlags` TEXT NOT NULL,
                                `createdAt` INTEGER NOT NULL,
                                PRIMARY KEY(`id`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            INSERT INTO pages VALUES (
                                'p1', 'd1', 0, '/orig.jpg', NULL, NULL, 100, 200, 0, NULL,
                                'CLEAN_TEXT', 'PROCESSED', '', 123456
                            )
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        val sqliteDb = helper.writableDatabase
        ScannerDatabase.MIGRATION_1_2.migrate(sqliteDb)

        val cursor = sqliteDb.query("SELECT rotationDegrees FROM pages WHERE id = 'p1'")
        assertTrue(cursor.moveToFirst())
        assertEquals(0, cursor.getInt(0))
        cursor.close()
        helper.close()
        ctx.deleteDatabase(dbName)
    }

    @Test
    fun applyProfileToDocument_appliesEffectAcrossAllPagesWithProgress() = runTest {
        val doc = repo.createDraftDocument("Batch Effect Test")
        val makeJpg = { tint: Int ->
            val b = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
            b.eraseColor(tint)
            val baos = ByteArrayOutputStream()
            b.compress(Bitmap.CompressFormat.JPEG, 90, baos)
            b.recycle()
            baos.toByteArray()
        }
        repo.importOriginalPage(doc.id, ByteArrayInputStream(makeJpg(Color.rgb(245, 240, 230))), cornersNormalized = PageQuad.fullFrame().serializeNormalized())
        repo.importOriginalPage(doc.id, ByteArrayInputStream(makeJpg(Color.rgb(230, 245, 240))), cornersNormalized = PageQuad.fullFrame().serializeNormalized())
        repo.importOriginalPage(doc.id, ByteArrayInputStream(makeJpg(Color.rgb(240, 235, 248))), cornersNormalized = PageQuad.fullFrame().serializeNormalized())

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val updated = pipeline.applyProfileToDocument(doc.id, EnhancementProfile.BLACK_AND_WHITE) { done, total ->
            progressEvents += (done to total)
        }

        assertEquals(3, updated)
        assertEquals(listOf(1 to 3, 2 to 3, 3 to 3), progressEvents)
        val pages = repo.getPages(doc.id)
        assertEquals(3, pages.size)
        assertTrue(pages.all { it.enhancementProfile == EnhancementProfile.BLACK_AND_WHITE })
        assertTrue(pages.all { it.processingStatus == ProcessingStage.PROCESSED })
    }

    @Test
    fun replaceOriginalPage_replacesExactMiddlePageInPlaceAndClearsStaleOcr() = runTest {
        val doc = repo.createDraftDocument("Replace In Place Test")
        val makeJpg = { w: Int, h: Int, tint: Int ->
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            b.eraseColor(tint)
            val baos = ByteArrayOutputStream()
            b.compress(Bitmap.CompressFormat.JPEG, 92, baos)
            b.recycle()
            baos.toByteArray()
        }
        val p1 = repo.importOriginalPage(doc.id, ByteArrayInputStream(makeJpg(240, 320, Color.rgb(240, 240, 240))))
        val p2 = repo.importOriginalPage(doc.id, ByteArrayInputStream(makeJpg(240, 320, Color.rgb(200, 200, 200))))
        val p3 = repo.importOriginalPage(doc.id, ByteArrayInputStream(makeJpg(240, 320, Color.rgb(230, 230, 230))))

        // Attach stale OCR to p2
        repo.replaceOcrBlocks(
            p2.id,
            listOf(OcrBlock("stale1", p2.id, "Old blurry text", DocumentBlockType.PARAGRAPH.name, "0.1,0.1,0.9,0.2", 0.7f, 0))
        )
        assertEquals(1, repo.getOcrBlocksForDocument(doc.id).size)

        // Replace middle page p2 with a new larger image
        val replaced = repo.replaceOriginalPage(
            pageId = p2.id,
            inputStream = ByteArrayInputStream(makeJpg(360, 480, Color.rgb(250, 248, 242)))
        )

        assertEquals(p2.id, replaced.id)
        assertEquals(1, replaced.pageIndex) // Exact same middle position!
        assertEquals(360, replaced.width)
        assertEquals(480, replaced.height)
        assertEquals(ProcessingStage.CAPTURED, replaced.processingStatus)
        assertNull(replaced.processedPath)

        // Document order remains [p1, p2, p3] and stale OCR is cleared
        val pages = repo.getPages(doc.id)
        assertEquals(listOf(p1.id, p2.id, p3.id), pages.map { it.id })
        assertEquals(listOf(0, 1, 2), pages.map { it.pageIndex })
        assertTrue(repo.getOcrBlocksForDocument(doc.id).isEmpty())
    }

    @Test
    fun sizeCompressionPreset_reducesPdfDocxAndZipFileSizesSignificantly() = runTest {
        // Create a rich textured 1400x1800 page so compression differences are pronounced
        val bmp = Bitmap.createBitmap(1400, 1800, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(1400 * 1800)
        for (y in 0 until 1800) {
            val row = y * 1400
            for (x in 0 until 1400) {
                val pattern = ((x * 7 + y * 13) xor (x * y)) and 0x7F
                val v = (120 + pattern).coerceAtMost(255)
                pixels[row + x] = Color.rgb(v, (v * 9) / 10, (v * 8) / 10)
            }
        }
        bmp.setPixels(pixels, 0, 1400, 0, 0, 1400, 1800)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 95, baos)
        bmp.recycle()

        val doc = repo.createDraftDocument("Compression Benchmark")
        repo.importOriginalPage(doc.id, ByteArrayInputStream(baos.toByteArray()))

        for (fmt in listOf(ExportFormat.PDF_IMAGE, ExportFormat.DOCX_ORIGINAL_LAYOUT, ExportFormat.IMAGES_JPG)) {
            val high = exportManager.exportDocument(
                doc.id,
                ExportOptions(
                    format = fmt,
                    jpegQuality = CompressionPreset.HIGH_QUALITY.jpegQuality,
                    maxLongSidePx = CompressionPreset.HIGH_QUALITY.maxLongSidePx,
                    compressionPreset = CompressionPreset.HIGH_QUALITY
                )
            )
            val compressed = exportManager.exportDocument(
                doc.id,
                ExportOptions(
                    format = fmt,
                    jpegQuality = CompressionPreset.MAX_COMPRESSION.jpegQuality,
                    maxLongSidePx = CompressionPreset.MAX_COMPRESSION.maxLongSidePx,
                    compressionPreset = CompressionPreset.MAX_COMPRESSION
                )
            )
            assertEquals(ExportStatus.VALIDATED, high.record.status)
            assertEquals(ExportStatus.VALIDATED, compressed.record.status)
            assertTrue(
                "Expected $fmt MAX_COMPRESSION (${compressed.byteSize}B) < HIGH_QUALITY (${high.byteSize}B)",
                compressed.byteSize < high.byteSize
            )
        }

        // Verify clean title extraction for imported PDFs
        assertEquals("Physics_Chapter_3", DocumentImportHelper.cleanTitleFromFileName("Physics_Chapter_3.pdf", "Fallback"))
        assertEquals("Fallback", DocumentImportHelper.cleanTitleFromFileName("   ", "Fallback"))
    }

    @Test
    fun targetMaxBytes_binarySearchFitsPdfUnderExactKbLimit() = runTest {
        val bmp = Bitmap.createBitmap(1400, 1800, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(1400 * 1800)
        for (y in 0 until 1800) {
            val row = y * 1400
            for (x in 0 until 1400) {
                val pattern = ((x * 5 + y * 11) xor (x * y)) and 0x5F
                val v = (140 + pattern).coerceAtMost(255)
                pixels[row + x] = Color.rgb(v, v, (v * 9) / 10)
            }
        }
        bmp.setPixels(pixels, 0, 1400, 0, 0, 1400, 1800)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 95, baos)
        bmp.recycle()

        val doc = repo.createDraftDocument("Portal Upload Test")
        repo.importOriginalPage(doc.id, ByteArrayInputStream(baos.toByteArray()))

        val targetLimit = 100L * 1024L // 100 KB
        val out = exportManager.exportDocument(
            doc.id,
            ExportOptions(
                format = ExportFormat.PDF_IMAGE,
                targetMaxBytes = targetLimit
            )
        )
        assertEquals(ExportStatus.VALIDATED, out.record.status)
        assertTrue(
            "Expected PDF (${out.byteSize} B) to fit under 100 KB ($targetLimit B)",
            out.byteSize <= targetLimit
        )
    }

    @Test
    fun idCardComposer_andPrivacyWatermark_workOfflineWithoutAlteringOriginals() = runTest {
        val frontFile = tempFolder.newFile("id_front.jpg")
        val backFile = tempFolder.newFile("id_back.jpg")
        val fBmp = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(220, 235, 250)) }
        val bBmp = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(250, 238, 220)) }
        frontFile.outputStream().use { fBmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        backFile.outputStream().use { bBmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        fBmp.recycle()
        bBmp.recycle()

        val a4Bytes = IdCardComposer.composeFrontAndBackToA4Jpeg(frontFile, backFile, outWidth = 827, outHeight = 1169)
        val a4Decoded = BitmapFactory.decodeByteArray(a4Bytes, 0, a4Bytes.size)
        assertNotNull(a4Decoded)
        assertEquals(827, a4Decoded.width)
        assertEquals(1169, a4Decoded.height)
        a4Decoded.recycle()

        // Import A4 ID page and export with Privacy Watermark
        val doc = repo.createDraftDocument("Aadhaar ID")
        val page = repo.importOriginalPage(doc.id, ByteArrayInputStream(a4Bytes))
        val origBefore = File(page.originalPath).readBytes()

        val wmOut = exportManager.exportDocument(
            doc.id,
            ExportOptions(
                format = ExportFormat.PDF_IMAGE,
                watermarkText = "FOR KYC ONLY · 10 DEC 2026"
            )
        )
        assertEquals(ExportStatus.VALIDATED, wmOut.record.status)
        assertArrayEquals(origBefore, File(page.originalPath).readBytes())

        // Verify WatermarkRenderer draws cleanly on a blank white page
        val plain = Bitmap.createBitmap(400, 500, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val marked = WatermarkRenderer.applyDiagonalWatermark(plain, "FOR KYC ONLY")
        assertEquals(400, marked.width)
        assertEquals(500, marked.height)
        marked.recycle()
    }

    @Test
    fun mergeDocuments_combinesPagesInOrderWithoutTouchingOriginals() = runTest {
        val makeJpg = { tint: Int ->
            val b = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
            b.eraseColor(tint)
            val baos = ByteArrayOutputStream()
            b.compress(Bitmap.CompressFormat.JPEG, 90, baos)
            b.recycle()
            baos.toByteArray()
        }
        val d1 = repo.createDraftDocument("Doc A")
        repo.importOriginalPage(d1.id, ByteArrayInputStream(makeJpg(Color.rgb(240, 240, 240))))
        repo.importOriginalPage(d1.id, ByteArrayInputStream(makeJpg(Color.rgb(225, 225, 225))))

        val d2 = repo.createDraftDocument("Doc B")
        repo.importOriginalPage(d2.id, ByteArrayInputStream(makeJpg(Color.rgb(210, 220, 235))))

        val merged = repo.mergeDocuments(listOf(d1.id, d2.id), "Combined Report")
        val mergedPages = repo.getPages(merged.id)
        assertEquals("Combined Report", merged.title)
        assertEquals(3, mergedPages.size)
        assertEquals(listOf(0, 1, 2), mergedPages.map { it.pageIndex })

        // Originals remain untouched
        assertEquals(2, repo.getPages(d1.id).size)
        assertEquals(1, repo.getPages(d2.id).size)
    }
}
