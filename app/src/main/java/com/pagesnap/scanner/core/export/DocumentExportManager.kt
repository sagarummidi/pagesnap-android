package com.pagesnap.scanner.core.export

import android.graphics.Bitmap
import com.pagesnap.scanner.core.common.AppError
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.common.ErrorCode
import com.pagesnap.scanner.core.common.ExifBitmapDecoder
import com.pagesnap.scanner.core.common.SafeLogger
import com.pagesnap.scanner.core.data.model.ExportFormat
import com.pagesnap.scanner.core.data.model.ExportStatus
import com.pagesnap.scanner.core.data.model.OcrBlock
import com.pagesnap.scanner.core.data.model.Page
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import com.pagesnap.scanner.core.storage.PageFileStorage
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.max

class DocumentExportManager(
    private val rootDir: File,
    private val repository: DocumentRepository,
    private val storage: PageFileStorage,
    private val dispatchers: DispatcherProvider
) {
    private val exportsDir: File get() = File(rootDir, "exports").apply { mkdirs() }
    private val tempDir: File get() = File(rootDir, "temp").apply { mkdirs() }

    /**
     * Ordered compression ladder from sharpest to smallest for exact Target-KB binary search.
     */
    private val targetCompressionLadder = listOf(
        1900 to 88,
        1700 to 80,
        1500 to 72,
        1300 to 64,
        1150 to 54,
        1000 to 46,
        880 to 38,
        740 to 30,
        600 to 24,
        480 to 18
    )

    suspend fun exportDocument(
        documentId: String,
        options: ExportOptions
    ): ExportOutcome = withContext(dispatchers.io) {
        val doc = repository.getDocument(documentId)
            ?: throw AppError.FileWriteFailed("Document not found: $documentId")
        val allPages = repository.getPages(documentId)
        val indices = PageRangeParser.parse(options.pageRangeText, allPages.size)
        val selectedPages = indices.map { allPages[it] }
        if (selectedPages.isEmpty()) {
            throw AppError.FileWriteFailed("No pages selected for export.")
        }

        val ext = when (options.format) {
            ExportFormat.PDF_IMAGE, ExportFormat.PDF_SEARCHABLE -> "pdf"
            ExportFormat.DOCX_ORIGINAL_LAYOUT, ExportFormat.DOCX_EDITABLE -> "docx"
            ExportFormat.TXT -> "txt"
            ExportFormat.MARKDOWN -> "md"
            ExportFormat.IMAGES_JPG -> "zip"
        }
        val safeBase = (options.customFileName?.trim().takeIf { !it.isNullOrBlank() } ?: doc.title)
            .replace(Regex("[^a-zA-Z0-9._ -]"), "_")
            .trim()
            .ifEmpty { "PageSnap_Scan" }
            .removeSuffix(".$ext")
        val finalName = "$safeBase.$ext"
        val finalFile = File(exportsDir, "${System.currentTimeMillis()}_$finalName")
        val tmpFile = File(tempDir, "exp_${System.nanoTime()}.$ext.tmp")

        val ocrByPage = repository.getOcrBlocksForDocument(documentId).groupBy { it.pageId }
        val ocrCoveredPages = selectedPages.count { !ocrByPage[it.id].isNullOrEmpty() }
        var hasSearchableLayer = false

        try {
            storage.ensureFreeSpace(selectedPages.size * 512L * 1024L)

            val isCompressibleFormat = options.format == ExportFormat.PDF_IMAGE ||
                options.format == ExportFormat.PDF_SEARCHABLE ||
                options.format == ExportFormat.DOCX_ORIGINAL_LAYOUT ||
                options.format == ExportFormat.IMAGES_JPG

            val targetBytes = options.targetMaxBytes?.takeIf { it > 0L }

            if (isCompressibleFormat && targetBytes != null) {
                var lo = 0
                var hi = targetCompressionLadder.lastIndex
                var bestIdx = hi
                while (lo <= hi) {
                    val mid = (lo + hi) ushr 1
                    val (maxSide, qual) = targetCompressionLadder[mid]
                    val candidateOpts = options.copy(maxLongSidePx = maxSide, jpegQuality = qual)
                    hasSearchableLayer = renderExportToFile(doc.title, selectedPages, ocrByPage, candidateOpts, tmpFile)
                    if (tmpFile.length() <= targetBytes) {
                        bestIdx = mid
                        hi = mid - 1
                    } else {
                        lo = mid + 1
                    }
                }
                val (bestSide, bestQual) = targetCompressionLadder[bestIdx]
                hasSearchableLayer = renderExportToFile(
                    doc.title,
                    selectedPages,
                    ocrByPage,
                    options.copy(maxLongSidePx = bestSide, jpegQuality = bestQual),
                    tmpFile
                )
            } else {
                hasSearchableLayer = renderExportToFile(doc.title, selectedPages, ocrByPage, options, tmpFile)
            }

            ExportValidator.validate(
                file = tmpFile,
                format = options.format,
                expectedPageCount = selectedPages.size,
                expectSearchableTextLayer = hasSearchableLayer
            )

            try {
                Files.move(tmpFile.toPath(), finalFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                if (!tmpFile.renameTo(finalFile)) {
                    throw AppError.FileWriteFailed("Failed to finalize exported file.")
                }
            }

            val record = repository.recordExportStub(
                documentId = documentId,
                format = options.format,
                mode = options.paperSize.name,
                filePath = finalFile.absolutePath,
                status = ExportStatus.VALIDATED
            )
            SafeLogger.info("DocumentExportManager", "export_validated", mapOf("format" to options.format.name, "pages" to selectedPages.size))

            ExportOutcome(
                record = record,
                fileName = finalName,
                byteSize = finalFile.length(),
                pageCountIncluded = selectedPages.size,
                hasSearchableTextLayer = hasSearchableLayer,
                ocrCoveredPages = ocrCoveredPages
            )
        } catch (e: Exception) {
            tmpFile.delete()
            finalFile.delete()
            runCatching {
                repository.recordExportStub(
                    documentId = documentId,
                    format = options.format,
                    mode = options.paperSize.name,
                    filePath = "",
                    status = ExportStatus.FAILED_RETRYABLE
                )
            }
            SafeLogger.error("DocumentExportManager", "export_failed", ErrorCode.FILE_WRITE_FAILED, e)
            throw e
        }
    }

    private fun renderExportToFile(
        docTitle: String,
        selectedPages: List<Page>,
        ocrByPage: Map<String, List<OcrBlock>>,
        options: ExportOptions,
        outFile: File
    ): Boolean {
        return when (options.format) {
            ExportFormat.PDF_IMAGE -> {
                PdfExporter.export(selectedPages, ocrByPage, options, includeSearchableText = false, outputFile = outFile)
                false
            }
            ExportFormat.PDF_SEARCHABLE -> {
                PdfExporter.export(selectedPages, ocrByPage, options, includeSearchableText = true, outputFile = outFile)
            }
            ExportFormat.DOCX_ORIGINAL_LAYOUT -> {
                DocxExporter.exportOriginalLayout(selectedPages, options, outFile)
                false
            }
            ExportFormat.DOCX_EDITABLE -> {
                DocxExporter.exportEditableDocument(docTitle, selectedPages, ocrByPage, options, outFile)
                false
            }
            ExportFormat.TXT -> {
                TextExporter.exportPlainText(docTitle, selectedPages, ocrByPage, outFile)
                false
            }
            ExportFormat.MARKDOWN -> {
                TextExporter.exportMarkdown(docTitle, selectedPages, ocrByPage, outFile)
                false
            }
            ExportFormat.IMAGES_JPG -> {
                val maxSide = options.maxLongSidePx.coerceIn(420, 2400)
                val quality = options.jpegQuality.coerceIn(18, 96)
                ZipOutputStream(BufferedOutputStream(FileOutputStream(outFile))).use { zip ->
                    selectedPages.forEachIndexed { idx, pg ->
                        val usingOrig = pg.processedPath == null
                        val src = File(pg.processedPath ?: pg.originalPath)
                        val raw = ExifBitmapDecoder.decodeUprightBounded(
                            file = src,
                            maxLongSide = maxSide,
                            extraRotationDegrees = if (usingOrig) pg.rotationDegrees else 0
                        )
                        zip.putNextEntry(ZipEntry("page_${idx + 1}.jpg"))
                        if (raw != null) {
                            val longSide = max(raw.width, raw.height)
                            val scaled = if (longSide > maxSide) {
                                val ratio = maxSide.toFloat() / longSide.toFloat()
                                Bitmap.createScaledBitmap(
                                    raw,
                                    (raw.width * ratio).toInt().coerceAtLeast(1),
                                    (raw.height * ratio).toInt().coerceAtLeast(1),
                                    true
                                ).also { if (it !== raw) raw.recycle() }
                            } else raw
                            val finalBmp = if (!options.watermarkText.isNullOrBlank()) {
                                WatermarkRenderer.applyDiagonalWatermark(scaled, options.watermarkText)
                                    .also { if (it !== scaled) scaled.recycle() }
                            } else scaled
                            try {
                                val baos = ByteArrayOutputStream()
                                finalBmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                                zip.write(baos.toByteArray())
                            } finally {
                                finalBmp.recycle()
                            }
                        } else {
                            FileInputStream(src).use { it.copyTo(zip) }
                        }
                        zip.closeEntry()
                    }
                }
                false
            }
        }
    }
}
