package com.pagesnap.scanner.core.export

import com.pagesnap.scanner.core.data.model.ExportFormat
import com.pagesnap.scanner.core.data.model.ExportRecord

enum class PaperSize(val label: String, val widthPt: Float, val heightPt: Float) {
    A4("A4 (210 × 297 mm)", 595.28f, 841.89f),
    LETTER("US Letter (8.5 × 11 in)", 612f, 792f),
    FIT_TO_PAGE("Fit to Scanned Page", 595.28f, 841.89f)
}

enum class CompressionPreset(
    val label: String,
    val jpegQuality: Int,
    val maxLongSidePx: Int,
    val description: String
) {
    HIGH_QUALITY("Original", 92, 2048, "Sharpest detail · largest file"),
    BALANCED("Balanced", 78, 1650, "Crisp text · ~40% smaller"),
    SMALL_SIZE("Small", 58, 1280, "Great for WhatsApp & sharing"),
    MAX_COMPRESSION("Max Compress", 40, 960, "Smallest file · email & portals")
}

data class ExportOptions(
    val format: ExportFormat = ExportFormat.PDF_SEARCHABLE,
    val paperSize: PaperSize = PaperSize.A4,
    val jpegQuality: Int = 85,
    val maxLongSidePx: Int = 2048,
    val compressionPreset: CompressionPreset = CompressionPreset.BALANCED,
    val targetMaxBytes: Long? = null, // Optional exact size cap (e.g. 200 * 1024L for 200 KB)
    val watermarkText: String? = null, // Optional diagonal privacy watermark (e.g. "FOR KYC ONLY")
    val pdfPassword: String? = null, // Optional PDF 1.4 128-bit password protection
    val includePageNumbers: Boolean = false,
    val pageRangeText: String = "", // Blank = all pages; supports e.g. "1-3, 5"
    val customFileName: String? = null
)

data class ExportOutcome(
    val record: ExportRecord,
    val fileName: String,
    val byteSize: Long,
    val pageCountIncluded: Int,
    val hasSearchableTextLayer: Boolean,
    val ocrCoveredPages: Int = 0
)

object PageRangeParser {
    /**
     * Parses 1-based user page range strings like "1-3, 5" into sorted 0-based indices.
     * Blank input returns all indices [0 until totalPages].
     */
    fun parse(rangeText: String, totalPages: Int): List<Int> {
        if (totalPages <= 0) return emptyList()
        val trimmed = rangeText.trim()
        if (trimmed.isEmpty()) return (0 until totalPages).toList()

        val result = linkedSetOf<Int>()
        for (token in trimmed.split(",")) {
            val part = token.trim()
            if (part.isEmpty()) continue
            if ("-" in part) {
                val bounds = part.split("-").mapNotNull { it.trim().toIntOrNull() }
                if (bounds.size == 2) {
                    val start = bounds[0].coerceIn(1, totalPages)
                    val end = bounds[1].coerceIn(start, totalPages)
                    for (p in start..end) result += (p - 1)
                }
            } else {
                val single = part.toIntOrNull()
                if (single != null && single in 1..totalPages) {
                    result += (single - 1)
                }
            }
        }
        return if (result.isEmpty()) (0 until totalPages).toList() else result.sorted()
    }
}
