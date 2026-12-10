package com.pagesnap.scanner.core.export

import com.pagesnap.scanner.core.common.AppError
import com.pagesnap.scanner.core.data.model.ExportFormat
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

/**
 * Independent post-export validator that reopens and verifies generated artifacts
 * before any export is marked VALIDATED.
 */
object ExportValidator {

    fun validate(
        file: File,
        format: ExportFormat,
        expectedPageCount: Int,
        expectSearchableTextLayer: Boolean
    ) {
        if (!file.exists() || file.length() <= 0L) {
            throw AppError.FileWriteFailed("Export validation failed: output file missing or empty.")
        }

        when (format) {
            ExportFormat.PDF_IMAGE, ExportFormat.PDF_SEARCHABLE -> validatePdf(
                file = file,
                expectedPageCount = expectedPageCount,
                expectSearchableTextLayer = expectSearchableTextLayer
            )
            ExportFormat.DOCX_ORIGINAL_LAYOUT -> validateDocx(file, expectedPageCount, requireImages = true)
            ExportFormat.DOCX_EDITABLE -> validateDocx(file, expectedPageCount, requireImages = false)
            ExportFormat.TXT, ExportFormat.MARKDOWN -> {
                val text = file.readText(StandardCharsets.UTF_8)
                if (text.isBlank()) throw AppError.FileWriteFailed("Text export was blank.")
            }
            ExportFormat.IMAGES_JPG -> {
                ZipFile(file).use { zip ->
                    if (zip.size() < expectedPageCount) {
                        throw AppError.FileWriteFailed("Image archive missing pages.")
                    }
                }
            }
        }
    }

    private fun validatePdf(file: File, expectedPageCount: Int, expectSearchableTextLayer: Boolean) {
        val bytes = file.readBytes()
        val latin1 = String(bytes, StandardCharsets.ISO_8859_1)
        if (!latin1.startsWith("%PDF-1.4")) {
            throw AppError.FileWriteFailed("PDF validation failed: invalid header.")
        }
        if (!latin1.contains("xref") || !latin1.trimEnd().endsWith("%%EOF")) {
            throw AppError.FileWriteFailed("PDF validation failed: missing xref or %%EOF trailer.")
        }
        if (!latin1.contains("/Count $expectedPageCount")) {
            throw AppError.FileWriteFailed("PDF validation failed: page count mismatch (expected $expectedPageCount).")
        }
        val isEncrypted = latin1.contains("/Encrypt ")
        if (expectSearchableTextLayer && !isEncrypted && !latin1.contains("3 Tr")) {
            throw AppError.FileWriteFailed("PDF validation failed: expected invisible OCR text layer not found.")
        }
    }

    private fun validateDocx(file: File, expectedPageCount: Int, requireImages: Boolean) {
        ZipFile(file).use { zip ->
            val required = listOf(
                "[Content_Types].xml",
                "_rels/.rels",
                "word/document.xml",
                "word/_rels/document.xml.rels"
            )
            for (entryName in required) {
                val entry = zip.getEntry(entryName)
                    ?: throw AppError.FileWriteFailed("DOCX validation failed: missing $entryName")
                if (entry.size == 0L) {
                    throw AppError.FileWriteFailed("DOCX validation failed: empty $entryName")
                }
            }
            if (requireImages) {
                for (p in 1..expectedPageCount) {
                    val imgEntry = zip.getEntry("word/media/page_$p.jpg")
                        ?: throw AppError.FileWriteFailed("DOCX validation failed: missing page_$p.jpg")
                    if (imgEntry.size == 0L) {
                        throw AppError.FileWriteFailed("DOCX validation failed: empty page_$p.jpg")
                    }
                }
            } else {
                val docEntry = zip.getEntry("word/document.xml")!!
                val xml = zip.getInputStream(docEntry).bufferedReader(StandardCharsets.UTF_8).readText()
                if (!xml.contains("<w:t")) {
                    throw AppError.FileWriteFailed("Editable DOCX validation failed: missing text runs.")
                }
            }
        }
    }
}
