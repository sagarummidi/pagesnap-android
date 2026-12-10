package com.pagesnap.scanner.core.data.model

import com.pagesnap.scanner.core.common.ProcessingStage

enum class ReadingDirection {
    LTR,
    RTL
}

enum class ScanMode {
    SINGLE_PAGE,
    DOUBLE_PAGE_BOOK,
    ID_CARD
}

enum class EnhancementProfile {
    ORIGINAL_COLOR,
    BOOK_CLEAN,
    GRAYSCALE,
    BLACK_AND_WHITE,
    NOTES
}

enum class QualityFlag {
    BLURRY,
    LOW_LIGHT,
    CLIPPED,
    OCCLUDED,
    EXCESSIVE_SHADOW,
    LOW_CORNER_CONFIDENCE
}

enum class ExportFormat {
    PDF_IMAGE,
    PDF_SEARCHABLE,
    DOCX_ORIGINAL_LAYOUT,
    DOCX_EDITABLE,
    TXT,
    MARKDOWN,
    IMAGES_JPG
}

enum class ExportStatus {
    QUEUED,
    RUNNING,
    VALIDATED,
    FAILED_RETRYABLE
}

data class Document(
    val id: String,
    val title: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val category: String? = null,
    val pageCount: Int = 0,
    val readingDirection: ReadingDirection = ReadingDirection.LTR,
    val status: ProcessingStage = ProcessingStage.NEW,
    val deletedAtEpochMs: Long? = null
)

data class Page(
    val id: String,
    val documentId: String,
    val pageIndex: Int,
    val originalPath: String,
    val processedPath: String? = null,
    val thumbnailPath: String? = null,
    val width: Int,
    val height: Int,
    val captureTimestampEpochMs: Long,
    val processingStatus: ProcessingStage = ProcessingStage.CAPTURED,
    val qualityFlags: Set<QualityFlag> = emptySet(),
    val isSpread: Boolean = false,
    val enhancementProfile: EnhancementProfile = EnhancementProfile.ORIGINAL_COLOR,
    val cornersNormalized: String? = null,
    val rotationDegrees: Int = 0
)

data class OcrBlock(
    val id: String,
    val pageId: String,
    val text: String,
    val blockType: String? = null,
    val boundingBox: String,
    val confidence: Float? = null,
    val readingOrder: Int
)

data class ExportRecord(
    val id: String,
    val documentId: String,
    val format: ExportFormat,
    val mode: String,
    val filePath: String,
    val createdAtEpochMs: Long,
    val status: ExportStatus,
    val errorCode: String? = null
)
