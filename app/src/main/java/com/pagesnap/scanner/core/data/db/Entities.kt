package com.pagesnap.scanner.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.pagesnap.scanner.core.common.ProcessingStage
import com.pagesnap.scanner.core.data.model.Document
import com.pagesnap.scanner.core.data.model.EnhancementProfile
import com.pagesnap.scanner.core.data.model.ExportFormat
import com.pagesnap.scanner.core.data.model.ExportRecord
import com.pagesnap.scanner.core.data.model.ExportStatus
import com.pagesnap.scanner.core.data.model.OcrBlock
import com.pagesnap.scanner.core.data.model.Page
import com.pagesnap.scanner.core.data.model.QualityFlag
import com.pagesnap.scanner.core.data.model.ReadingDirection

@Entity(tableName = "documents")
data class DocumentEntity(
    @PrimaryKey val id: String,
    val title: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val category: String?,
    val pageCount: Int,
    val readingDirection: ReadingDirection,
    val status: ProcessingStage,
    val deletedAtEpochMs: Long?
)

@Entity(
    tableName = "pages",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("documentId"), Index(value = ["documentId", "pageIndex"])]
)
data class PageEntity(
    @PrimaryKey val id: String,
    val documentId: String,
    val pageIndex: Int,
    val originalPath: String,
    val processedPath: String?,
    val thumbnailPath: String?,
    val width: Int,
    val height: Int,
    val captureTimestampEpochMs: Long,
    val processingStatus: ProcessingStage,
    val qualityFlagsSerialized: String,
    val isSpread: Boolean,
    val enhancementProfile: EnhancementProfile,
    val cornersNormalized: String?,
    @ColumnInfo(defaultValue = "0")
    val rotationDegrees: Int = 0
)

@Entity(
    tableName = "ocr_blocks",
    foreignKeys = [
        ForeignKey(
            entity = PageEntity::class,
            parentColumns = ["id"],
            childColumns = ["pageId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("pageId")]
)
data class OcrBlockEntity(
    @PrimaryKey val id: String,
    val pageId: String,
    val text: String,
    val blockType: String?,
    val boundingBox: String,
    val confidence: Float?,
    val readingOrder: Int
)

@Entity(
    tableName = "exports",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("documentId")]
)
data class ExportEntity(
    @PrimaryKey val id: String,
    val documentId: String,
    val format: ExportFormat,
    val mode: String,
    val filePath: String,
    val createdAtEpochMs: Long,
    val status: ExportStatus,
    val errorCode: String?
)

fun DocumentEntity.toDomain() = Document(
    id = id,
    title = title,
    createdAtEpochMs = createdAtEpochMs,
    updatedAtEpochMs = updatedAtEpochMs,
    category = category,
    pageCount = pageCount,
    readingDirection = readingDirection,
    status = status,
    deletedAtEpochMs = deletedAtEpochMs
)

fun Document.toEntity() = DocumentEntity(
    id = id,
    title = title,
    createdAtEpochMs = createdAtEpochMs,
    updatedAtEpochMs = updatedAtEpochMs,
    category = category,
    pageCount = pageCount,
    readingDirection = readingDirection,
    status = status,
    deletedAtEpochMs = deletedAtEpochMs
)

fun PageEntity.toDomain() = Page(
    id = id,
    documentId = documentId,
    pageIndex = pageIndex,
    originalPath = originalPath,
    processedPath = processedPath,
    thumbnailPath = thumbnailPath,
    width = width,
    height = height,
    captureTimestampEpochMs = captureTimestampEpochMs,
    processingStatus = processingStatus,
    qualityFlags = if (qualityFlagsSerialized.isBlank()) {
        emptySet()
    } else {
        qualityFlagsSerialized.split(",")
            .mapNotNull { name -> runCatching { QualityFlag.valueOf(name) }.getOrNull() }
            .toSet()
    },
    isSpread = isSpread,
    enhancementProfile = enhancementProfile,
    cornersNormalized = cornersNormalized,
    rotationDegrees = rotationDegrees
)

fun Page.toEntity() = PageEntity(
    id = id,
    documentId = documentId,
    pageIndex = pageIndex,
    originalPath = originalPath,
    processedPath = processedPath,
    thumbnailPath = thumbnailPath,
    width = width,
    height = height,
    captureTimestampEpochMs = captureTimestampEpochMs,
    processingStatus = processingStatus,
    qualityFlagsSerialized = qualityFlags.joinToString(",") { it.name },
    isSpread = isSpread,
    enhancementProfile = enhancementProfile,
    cornersNormalized = cornersNormalized,
    rotationDegrees = rotationDegrees
)

fun OcrBlockEntity.toDomain() = OcrBlock(
    id = id,
    pageId = pageId,
    text = text,
    blockType = blockType,
    boundingBox = boundingBox,
    confidence = confidence,
    readingOrder = readingOrder
)

fun OcrBlock.toEntity() = OcrBlockEntity(
    id = id,
    pageId = pageId,
    text = text,
    blockType = blockType,
    boundingBox = boundingBox,
    confidence = confidence,
    readingOrder = readingOrder
)

fun ExportEntity.toDomain() = ExportRecord(
    id = id,
    documentId = documentId,
    format = format,
    mode = mode,
    filePath = filePath,
    createdAtEpochMs = createdAtEpochMs,
    status = status,
    errorCode = errorCode
)

fun ExportRecord.toEntity() = ExportEntity(
    id = id,
    documentId = documentId,
    format = format,
    mode = mode,
    filePath = filePath,
    createdAtEpochMs = createdAtEpochMs,
    status = status,
    errorCode = errorCode
)
