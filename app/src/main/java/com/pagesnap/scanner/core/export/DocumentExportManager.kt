package com.pagesnap.scanner.core.export

import com.pagesnap.scanner.core.common.AppError
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.common.ErrorCode
import android.graphics.Bitmap
import com.pagesnap.scanner.core.common.ExifBitmapDecoder
import com.pagesnap.scanner.core.common.SafeLogger
import java.io.ByteArrayOutputStream
import kotlin.math.max
import com.pagesnap.scanner.core.data.model.ExportFormat
import com.pagesnap.scanner.core.data.model.ExportStatus
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import com.pagesnap.scanner.core.storage.PageFileStorage
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentExportManager(
    private val rootDir: File,
    private val repository: DocumentRepository,
    private val storage: PageFileStorage,
    private val dispatchers: DispatcherProvider
) {
    private val exportsDir: File get() = File(rootDir, "exports").apply { mkdirs() }
    private val tempDir: File get() = File(rootDir, "temp").apply { mkdirs() }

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
            ExportFormat.DOCX_ORIGINAL_LAYOUT -> "docx"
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
        var hasSearchableLayer = false

        try {
            storage.ensureFreeSpace(selectedPages.size * 512L * 1024L)
            when (options.format) {
                ExportFormat.PDF_IMAGE -> {
                    PdfExporter.export(selectedPages, ocrByPage, options, includeSearchableText = false, outputFile = tmpFile)
                }
                ExportFormat.PDF_SEARCHABLE -> {
                    hasSearchableLayer = PdfExporter.export(selectedPages, ocrByPage, options, includeSearchableText = true, outputFile = tmpFile)
                }
                ExportFormat.DOCX_ORIGINAL_LAYOUT -> {
                    DocxExporter.exportOriginalLayout(selectedPages, options, tmpFile)
                }
                ExportFormat.TXT -> {
                    TextExporter.exportPlainText(doc.title, selectedPages, ocrByPage, tmpFile)
                }
                ExportFormat.MARKDOWN -> {
                    TextExporter.exportMarkdown(doc.title, selectedPages, ocrByPage, tmpFile)
                }
                ExportFormat.IMAGES_JPG -> {
                    val maxSide = options.maxLongSidePx.coerceIn(640, 2400)
                    val quality = options.jpegQuality.coerceIn(35, 96)
                    ZipOutputStream(BufferedOutputStream(FileOutputStream(tmpFile))).use { zip ->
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
                                val bmp = if (longSide > maxSide) {
                                    val ratio = maxSide.toFloat() / longSide.toFloat()
                                    Bitmap.createScaledBitmap(
                                        raw,
                                        (raw.width * ratio).toInt().coerceAtLeast(1),
                                        (raw.height * ratio).toInt().coerceAtLeast(1),
                                        true
                                    ).also { if (it !== raw) raw.recycle() }
                                } else raw
                                try {
                                    val baos = ByteArrayOutputStream()
                                    bmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                                    zip.write(baos.toByteArray())
                                } finally {
                                    bmp.recycle()
                                }
                            } else {
                                FileInputStream(src).use { it.copyTo(zip) }
                            }
                            zip.closeEntry()
                        }
                    }
                }
            }

            // Validate before atomic publish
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
                hasSearchableTextLayer = hasSearchableLayer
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
}
