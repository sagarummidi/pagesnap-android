package com.pagesnap.scanner

import android.graphics.Bitmap
import android.graphics.Color
import com.pagesnap.scanner.core.data.model.EnhancementProfile
import com.pagesnap.scanner.core.data.model.ExportFormat
import com.pagesnap.scanner.core.data.model.OcrBlock
import com.pagesnap.scanner.core.data.model.Page
import com.pagesnap.scanner.core.data.model.QualityFlag
import com.pagesnap.scanner.core.export.DocxExporter
import com.pagesnap.scanner.core.export.ExportOptions
import com.pagesnap.scanner.core.export.ExportValidator
import com.pagesnap.scanner.core.export.PdfEncryptor
import com.pagesnap.scanner.core.export.PdfExporter
import com.pagesnap.scanner.core.vision.BookIntegrityAnalyzer
import com.pagesnap.scanner.core.vision.ImageEnhancer
import com.pagesnap.scanner.core.vision.IntegrityIssueType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BookV2FeatureTest {

    @Test
    fun bookCleanProfileLiftsSpineShadowWhilePreservingInk() {
        val w = 160
        val h = 160
        val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        // Left half bright paper (235), right half shadowed book gutter (115), dark text band at y=80
        for (y in 0 until h) {
            for (x in 0 until w) {
                val base = if (x < w / 2) 235 else 115
                val isInk = (y in 78..82 && x in 20..140)
                val v = if (isInk) 28 else base
                src.setPixel(x, y, Color.rgb(v, v, v))
            }
        }

        val cleaned = ImageEnhancer.enhance(src, EnhancementProfile.BOOK_CLEAN)
        val shadowPaper = Color.red(cleaned.getPixel(130, 40))
        val inkPixel = Color.red(cleaned.getPixel(130, 80))

        assertTrue("Shadowed paper should be lifted cleanly (got $shadowPaper)", shadowPaper >= 200)
        assertTrue("Printed text ink should stay dark (got $inkPixel)", inkPixel <= 95)
        src.recycle()
        cleaned.recycle()
    }

    @Test
    fun bookIntegrityDetectsMissingPagesDuplicatesAndChapters() {
        val pages = listOf(
            fakePage("p1", 0),
            fakePage("p2", 1, flags = setOf(QualityFlag.BLURRY)),
            fakePage("p3", 2),
            fakePage("p4", 3)
        )
        val ocrByPage = mapOf(
            "p1" to listOf(
                OcrBlock("b1", "p1", "Chapter 1: Foundations", "HEADING", "0.1,0.08,0.8,0.14", 0.95f, 0),
                OcrBlock("b2", "p1", "Digital signal processing converts analog waves into discrete samples for reliable offline computation.", "PARAGRAPH", "0.1,0.2,0.9,0.5", 0.94f, 1),
                OcrBlock("b3", "p1", "12", "PARAGRAPH", "0.45,0.90,0.55,0.95", 0.99f, 2)
            ),
            "p2" to listOf(
                // Printed page jumps from 12 to 15 -> missing 13 and 14!
                OcrBlock("b4", "p2", "Discrete Fourier transforms analyze frequency components across finite signal windows.", "PARAGRAPH", "0.1,0.2,0.9,0.5", 0.91f, 0),
                OcrBlock("b5", "p2", "15", "PARAGRAPH", "0.45,0.90,0.55,0.95", 0.99f, 1)
            ),
            "p3" to listOf(
                // Duplicate content of p1
                OcrBlock("b6", "p3", "Digital signal processing converts analog waves into discrete samples for reliable offline computation.", "PARAGRAPH", "0.1,0.2,0.9,0.5", 0.93f, 0),
                OcrBlock("b7", "p3", "16", "PARAGRAPH", "0.45,0.90,0.55,0.95", 0.98f, 1)
            ),
            "p4" to listOf(
                OcrBlock("b8", "p4", "14", "PARAGRAPH", "0.45,0.90,0.55,0.95", 0.98f, 0) // Out of order (14 after 16)
            )
        )

        val report = BookIntegrityAnalyzer.analyze(pages, ocrByPage)
        assertEquals(4, report.totalPages)
        assertEquals(4, report.ocrCoveredPages)
        assertEquals(1, report.chapters.size)
        assertEquals("Chapter 1: Foundations", report.chapters.first().title)

        val types = report.issues.map { it.type }.toSet()
        assertTrue("Expected MISSING_PAGE_GAP", IntegrityIssueType.MISSING_PAGE_GAP in types)
        assertTrue("Expected DUPLICATE_CONTENT", IntegrityIssueType.DUPLICATE_CONTENT in types)
        assertTrue("Expected OUT_OF_ORDER", IntegrityIssueType.OUT_OF_ORDER in types)
        assertTrue("Expected QUALITY_WARNING", IntegrityIssueType.QUALITY_WARNING in types)
    }

    @Test
    fun editableDocxReconstructsHeadingsParagraphsAndListsAndPassesValidation() {
        val outFile = File.createTempFile("editable_test_", ".docx")
        try {
            val pages = listOf(fakePage("p1", 0))
            val ocrByPage = mapOf(
                "p1" to listOf(
                    OcrBlock("b1", "p1", "Chapter 2: Signals", "HEADING", "0.1,0.1,0.8,0.16", 0.96f, 0),
                    OcrBlock("b2", "p1", "Sampling theorem guarantees perfect reconstruction.", "PARAGRAPH", "0.1,0.2,0.9,0.3", 0.95f, 1),
                    OcrBlock("b3", "p1", "- Nyquist rate\n- Anti-aliasing filter", "LIST_ITEM", "0.1,0.35,0.9,0.5", 0.94f, 2)
                )
            )

            DocxExporter.exportEditableDocument(
                docTitle = "ECE Notes",
                pages = pages,
                ocrByPage = ocrByPage,
                options = ExportOptions(format = ExportFormat.DOCX_EDITABLE),
                outputFile = outFile
            )

            ExportValidator.validate(
                file = outFile,
                format = ExportFormat.DOCX_EDITABLE,
                expectedPageCount = 1,
                expectSearchableTextLayer = false
            )

            ZipFile(outFile).use { zip ->
                val xml = zip.getInputStream(zip.getEntry("word/document.xml"))
                    .bufferedReader(StandardCharsets.UTF_8)
                    .readText()
                assertTrue(xml.contains("ECE Notes"))
                assertTrue(xml.contains("Chapter 2: Signals"))
                assertTrue(xml.contains("Sampling theorem guarantees perfect reconstruction."))
                assertTrue(xml.contains("Nyquist rate"))
            }
        } finally {
            outFile.delete()
        }
    }

    @Test
    fun pdfEncryptorAndPasswordProtectedPdfExportPassValidation() {
        val enc = PdfEncryptor("secret123")
        val plain = "Confidential KYC Page".toByteArray(StandardCharsets.UTF_8)
        val cipher = enc.encryptObjectBytes(5, plain)
        val decrypted = enc.encryptObjectBytes(5, cipher)
        assertEquals(String(plain, StandardCharsets.UTF_8), String(decrypted, StandardCharsets.UTF_8))

        val imgFile = File.createTempFile("enc_src_", ".jpg")
        val pdfFile = File.createTempFile("enc_out_", ".pdf")
        try {
            val bmp = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            imgFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            bmp.recycle()

            val pg = fakePage("p_enc", 0).copy(originalPath = imgFile.absolutePath)
            PdfExporter.export(
                pages = listOf(pg),
                ocrBlocksByPage = emptyMap(),
                options = ExportOptions(format = ExportFormat.PDF_IMAGE, pdfPassword = "secret123"),
                includeSearchableText = false,
                outputFile = pdfFile
            )
            ExportValidator.validate(
                file = pdfFile,
                format = ExportFormat.PDF_IMAGE,
                expectedPageCount = 1,
                expectSearchableTextLayer = false
            )
            val rawPdf = String(pdfFile.readBytes(), StandardCharsets.ISO_8859_1)
            assertTrue("Expected /Encrypt dictionary", rawPdf.contains("/Encrypt "))
            assertTrue("Expected /V 2 /R 3 /Length 128", rawPdf.contains("/V 2 /R 3 /Length 128"))
            assertTrue("Expected /ID array", rawPdf.contains("/ID ["))
        } finally {
            imgFile.delete()
            pdfFile.delete()
        }
    }

    private fun fakePage(id: String, idx: Int, flags: Set<QualityFlag> = emptySet()) = Page(
        id = id,
        documentId = "doc1",
        pageIndex = idx,
        originalPath = "/tmp/$id.jpg",
        width = 1000,
        height = 1400,
        captureTimestampEpochMs = 1000L + idx,
        qualityFlags = flags
    )
}
