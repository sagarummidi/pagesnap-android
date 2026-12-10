package com.pagesnap.scanner.core.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import com.pagesnap.scanner.core.common.AppError
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.common.ErrorCode
import com.pagesnap.scanner.core.common.ProcessingStage
import com.pagesnap.scanner.core.common.SafeLogger
import com.pagesnap.scanner.core.data.model.EnhancementProfile
import com.pagesnap.scanner.core.data.model.Page
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import com.pagesnap.scanner.core.storage.PageFileStorage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max

/**
 * Bounded sequential background processing pipeline (concurrency = 1 by default).
 * Always reads from immutable [Page.originalPath], runs high-res RGB+Chroma post-capture
 * edge refinement directly on the actual saved photo, writes a separate processed master,
 * updates thumbnail, and transitions Room processingStatus safely.
 */
class PageProcessingPipeline(
    private val repository: DocumentRepository,
    private val storage: PageFileStorage,
    private val dispatchers: DispatcherProvider
) {
    private val processingMutex = Mutex()

    suspend fun autoDetectCorners(
        pageId: String,
        extraRotationDegrees: Int = 0
    ): PageQuad? = withContext(dispatchers.default) {
        val current = repository.getPage(pageId) ?: return@withContext null
        val originalFile = File(current.originalPath)
        if (!originalFile.exists() || originalFile.length() == 0L) return@withContext null
        val decoded = decodeExifNormalizedBounded(originalFile, maxLongSide = 1280, extraRotationDegrees = extraRotationDegrees)
            ?: return@withContext null
        try {
            PageEdgeRefiner.detectAndRefineOnBitmap(
                bitmap = decoded,
                isSpread = current.isSpread,
                priorQuad = null
            )
        } finally {
            decoded.recycle()
        }
    }

    suspend fun processPage(
        pageId: String,
        profile: EnhancementProfile? = null,
        extraRotationDegrees: Int = 0,
        conservativeMargin: Float = 0.008f,
        skipAutoRedetect: Boolean = false
    ): Page = processingMutex.withLock {
        withContext(dispatchers.default) {
            val current = repository.getPage(pageId)
                ?: throw AppError.FileWriteFailed("Page record not found: $pageId")
            val targetProfile = profile ?: current.enhancementProfile

            repository.updatePage(current.copy(processingStatus = ProcessingStage.PROCESSING))

            try {
                val originalFile = File(current.originalPath)
                if (!originalFile.exists() || originalFile.length() == 0L) {
                    throw AppError.EmptyOrCorruptImage("Original file missing or empty.")
                }

                val decoded = decodeExifNormalizedBounded(originalFile, maxLongSide = 2048, extraRotationDegrees = extraRotationDegrees)
                    ?: throw AppError.EmptyOrCorruptImage("Could not decode original page bitmap.")

                var warped: Bitmap? = null
                var enhanced: Bitmap? = null
                try {
                    val savedQuad = PageQuad.deserializeNormalized(current.cornersNormalized)
                    val effectiveQuad = if (skipAutoRedetect) {
                        savedQuad
                    } else {
                        // High-res RGB+Chroma detection + 4-edge line intersection directly on actual captured photo
                        PageEdgeRefiner.detectAndRefineOnBitmap(
                            bitmap = decoded,
                            isSpread = current.isSpread,
                            priorQuad = savedQuad
                        ) ?: savedQuad
                    }

                    warped = if (effectiveQuad != null && effectiveQuad.isConvex()) {
                        PerspectiveWarper.warp(
                            source = decoded,
                            normalizedQuad = effectiveQuad,
                            conservativeMargin = conservativeMargin,
                            maxLongSide = 2048
                        )
                    } else {
                        decoded
                    }

                    enhanced = ImageEnhancer.enhance(warped, targetProfile)
                    val qualityFlags = PageQualityAnalyzer.analyze(enhanced, current.qualityFlags)

                    val jpgBytes = ByteArrayOutputStream().use { baos ->
                        enhanced.compress(Bitmap.CompressFormat.JPEG, 88, baos)
                        baos.toByteArray()
                    }

                    val saved = storage.saveProcessed(
                        documentId = current.documentId,
                        pageId = current.id,
                        bytes = jpgBytes
                    )
                    val thumb = storage.generateThumbnail(
                        documentId = current.documentId,
                        pageId = current.id,
                        sourcePath = saved.filePath
                    )

                    val updated = current.copy(
                        processedPath = saved.filePath,
                        thumbnailPath = thumb ?: current.thumbnailPath,
                        width = saved.width,
                        height = saved.height,
                        cornersNormalized = effectiveQuad?.serializeNormalized() ?: current.cornersNormalized,
                        processingStatus = ProcessingStage.PROCESSED,
                        qualityFlags = qualityFlags,
                        enhancementProfile = targetProfile
                    )
                    repository.updatePage(updated)
                    SafeLogger.info("PageProcessingPipeline", "page_processed", mapOf("profile" to targetProfile.name))
                    updated
                } finally {
                    if (enhanced != null && enhanced !== warped && enhanced !== decoded) enhanced.recycle()
                    if (warped != null && warped !== decoded) warped.recycle()
                    decoded.recycle()
                }
            } catch (e: Exception) {
                repository.updatePage(current.copy(processingStatus = ProcessingStage.FAILED_RETRYABLE))
                SafeLogger.error("PageProcessingPipeline", "page_processing_failed", ErrorCode.FILE_WRITE_FAILED, e)
                throw e
            }
        }
    }

    suspend fun processPendingPagesForDocument(documentId: String): Int {
        val pages = repository.getPages(documentId)
        var processedCount = 0
        for (page in pages) {
            if (page.processingStatus == ProcessingStage.CAPTURED ||
                page.processingStatus == ProcessingStage.FAILED_RETRYABLE
            ) {
                runCatching {
                    processPage(page.id)
                    processedCount++
                }
            }
        }
        return processedCount
    }

    suspend fun resetToOriginal(pageId: String): Page = processingMutex.withLock {
        withContext(dispatchers.io) {
            val current = repository.getPage(pageId)
                ?: throw AppError.FileWriteFailed("Page record not found: $pageId")
            current.processedPath?.let { path ->
                runCatching { File(path).delete() }
            }
            val thumb = storage.generateThumbnail(
                documentId = current.documentId,
                pageId = current.id,
                sourcePath = current.originalPath
            )
            val reset = current.copy(
                processedPath = null,
                thumbnailPath = thumb ?: current.thumbnailPath,
                enhancementProfile = EnhancementProfile.ORIGINAL_COLOR,
                processingStatus = ProcessingStage.READY_FOR_REVIEW
            )
            repository.updatePage(reset)
            reset
        }
    }

    private fun decodeExifNormalizedBounded(
        file: File,
        maxLongSide: Int,
        extraRotationDegrees: Int
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val maxDim = max(bounds.outWidth, bounds.outHeight)
        if (maxDim <= 0) return null

        var sample = 1
        while (maxDim / (sample * 2) >= maxLongSide) {
            sample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null

        val exifDeg = runCatching {
            when (ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        }.getOrDefault(0)

        val totalRotation = ((exifDeg + extraRotationDegrees) % 360 + 360) % 360
        if (totalRotation == 0) return raw

        val matrix = Matrix().apply { postRotate(totalRotation.toFloat()) }
        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (rotated !== raw) raw.recycle()
        return rotated
    }
}
