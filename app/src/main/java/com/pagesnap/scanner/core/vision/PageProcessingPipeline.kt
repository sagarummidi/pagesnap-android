package com.pagesnap.scanner.core.vision

import android.graphics.Bitmap
import com.pagesnap.scanner.core.common.AppError
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.common.ErrorCode
import com.pagesnap.scanner.core.common.ExifBitmapDecoder
import com.pagesnap.scanner.core.common.ProcessingStage
import com.pagesnap.scanner.core.common.SafeLogger
import com.pagesnap.scanner.core.data.model.EnhancementProfile
import com.pagesnap.scanner.core.data.model.Page
import com.pagesnap.scanner.core.data.model.ReadingDirection
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import com.pagesnap.scanner.core.storage.PageFileStorage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.roundToInt

/**
 * Bounded sequential background processing pipeline (concurrency = 1 by default).
 * Always reads from immutable [Page.originalPath], runs high-res RGB+Chroma post-capture
 * edge refinement directly on the actual saved photo, writes a separate processed master,
 * updates thumbnail, persists rotationDegrees, and supports 2-page book spread splitting.
 */
class PageProcessingPipeline(
    private val repository: DocumentRepository,
    private val storage: PageFileStorage,
    private val dispatchers: DispatcherProvider
) {
    private val processingMutex = Mutex()

    suspend fun autoDetectCorners(
        pageId: String,
        extraRotationDegrees: Int? = null
    ): PageQuad? = withContext(dispatchers.default) {
        val current = repository.getPage(pageId) ?: return@withContext null
        val originalFile = File(current.originalPath)
        val rot = extraRotationDegrees ?: current.rotationDegrees
        val decoded = ExifBitmapDecoder.decodeUprightBounded(
            file = originalFile,
            maxLongSide = 1280,
            extraRotationDegrees = rot
        ) ?: return@withContext null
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
        extraRotationDegrees: Int? = null,
        conservativeMargin: Float = 0.008f,
        skipAutoRedetect: Boolean = false
    ): Page = processingMutex.withLock {
        withContext(dispatchers.default) {
            val current = repository.getPage(pageId)
                ?: throw AppError.FileWriteFailed("Page record not found: $pageId")
            val targetProfile = profile ?: current.enhancementProfile
            val targetRotation = ((extraRotationDegrees ?: current.rotationDegrees) % 360 + 360) % 360

            repository.updatePage(current.copy(processingStatus = ProcessingStage.PROCESSING))

            try {
                val originalFile = File(current.originalPath)
                if (!originalFile.exists() || originalFile.length() == 0L) {
                    throw AppError.EmptyOrCorruptImage("Original file missing or empty.")
                }

                val decoded = ExifBitmapDecoder.decodeUprightBounded(
                    file = originalFile,
                    maxLongSide = 2048,
                    extraRotationDegrees = targetRotation
                ) ?: throw AppError.EmptyOrCorruptImage("Could not decode original page bitmap.")

                var warped: Bitmap? = null
                var enhanced: Bitmap? = null
                try {
                    val savedQuad = PageQuad.deserializeNormalized(current.cornersNormalized)
                    val effectiveQuad = if (skipAutoRedetect) {
                        savedQuad
                    } else {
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
                        rotationDegrees = targetRotation,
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

    /**
     * Splits a 2-page book spread cleanly into Left and Right single pages,
     * respecting the document's [ReadingDirection] (LTR: Left then Right; RTL: Right then Left).
     */
    suspend fun splitSpreadPage(pageId: String): Pair<Page, Page> = processingMutex.withLock {
        withContext(dispatchers.default) {
            val current = repository.getPage(pageId)
                ?: throw AppError.FileWriteFailed("Page record not found: $pageId")
            val doc = repository.getDocument(current.documentId)
            val isRtl = doc?.readingDirection == ReadingDirection.RTL

            val srcPath = current.processedPath ?: current.originalPath
            val srcFile = File(srcPath)
            val fullBmp = ExifBitmapDecoder.decodeUprightBounded(
                file = srcFile,
                maxLongSide = 2048,
                extraRotationDegrees = if (current.processedPath == null) current.rotationDegrees else 0
            ) ?: throw AppError.EmptyOrCorruptImage("Could not decode spread page to split.")

            var leftBmp: Bitmap? = null
            var rightBmp: Bitmap? = null
            try {
                val w = fullBmp.width
                val h = fullBmp.height
                if (w < 64 || h < 64) {
                    throw AppError.EmptyOrCorruptImage("Image too small to split into two pages.")
                }

                // Locate vertical spine valley in [42%..58%] of width, defaulting to 50%
                val splitX = findBestSpineSplitX(fullBmp)
                val overlap = (w * 0.008f).roundToInt().coerceAtLeast(0)
                val leftW = (splitX + overlap).coerceIn(32, w - 1)
                val rightStart = (splitX - overlap).coerceIn(1, w - 32)
                val rightW = w - rightStart

                leftBmp = Bitmap.createBitmap(fullBmp, 0, 0, leftW, h)
                rightBmp = Bitmap.createBitmap(fullBmp, rightStart, 0, rightW, h)

                val firstBmp = if (isRtl) rightBmp else leftBmp
                val secondBmp = if (isRtl) leftBmp else rightBmp

                val firstBytes = compressJpeg(firstBmp, 90)
                val secondBytes = compressJpeg(secondBmp, 90)

                // Update current page as first half
                val savedFirst = storage.saveProcessed(
                    documentId = current.documentId,
                    pageId = current.id,
                    bytes = firstBytes
                )
                val firstThumb = storage.generateThumbnail(
                    documentId = current.documentId,
                    pageId = current.id,
                    sourcePath = savedFirst.filePath
                )
                val updatedFirst = current.copy(
                    processedPath = savedFirst.filePath,
                    thumbnailPath = firstThumb ?: current.thumbnailPath,
                    width = savedFirst.width,
                    height = savedFirst.height,
                    isSpread = false,
                    processingStatus = ProcessingStage.PROCESSED
                )
                repository.updatePage(updatedFirst)

                // Import second half as a new page and insert right after current page
                val insertedSecond = repository.importOriginalPage(
                    documentId = current.documentId,
                    inputStream = ByteArrayInputStream(secondBytes),
                    isSpread = false,
                    cornersNormalized = PageQuad.fullFrame().serializeNormalized()
                )
                val savedSecondProc = storage.saveProcessed(
                    documentId = current.documentId,
                    pageId = insertedSecond.id,
                    bytes = secondBytes
                )
                val secondThumb = storage.generateThumbnail(
                    documentId = current.documentId,
                    pageId = insertedSecond.id,
                    sourcePath = savedSecondProc.filePath
                )
                val finalizedSecond = insertedSecond.copy(
                    processedPath = savedSecondProc.filePath,
                    thumbnailPath = secondThumb ?: insertedSecond.thumbnailPath,
                    width = savedSecondProc.width,
                    height = savedSecondProc.height,
                    enhancementProfile = current.enhancementProfile,
                    processingStatus = ProcessingStage.PROCESSED
                )
                repository.updatePage(finalizedSecond)

                // Reorder so finalizedSecond immediately follows updatedFirst
                val allPages = repository.getPages(current.documentId)
                val orderedIds = allPages.map { it.id }.filter { it != finalizedSecond.id }.toMutableList()
                val firstIdx = orderedIds.indexOf(updatedFirst.id)
                if (firstIdx >= 0) {
                    orderedIds.add(firstIdx + 1, finalizedSecond.id)
                    repository.reorderPages(current.documentId, orderedIds)
                }

                SafeLogger.info("PageProcessingPipeline", "spread_split_complete")
                updatedFirst to finalizedSecond
            } finally {
                leftBmp?.recycle()
                rightBmp?.recycle()
                fullBmp.recycle()
            }
        }
    }

    private fun findBestSpineSplitX(bmp: Bitmap): Int {
        val w = bmp.width
        val h = bmp.height
        val xStart = (w * 0.42f).roundToInt()
        val xEnd = (w * 0.58f).roundToInt()
        val yStart = (h * 0.15f).roundToInt()
        val yEnd = (h * 0.85f).roundToInt()
        val stepY = ((yEnd - yStart) / 48).coerceAtLeast(1)

        var bestX = w / 2
        var minAvgLum = Float.MAX_VALUE
        for (x in xStart..xEnd step 2) {
            var sum = 0L
            var cnt = 0
            var y = yStart
            while (y <= yEnd) {
                val c = bmp.getPixel(x, y)
                val lum = (77 * ((c shr 16) and 0xFF) + 150 * ((c shr 8) and 0xFF) + 29 * (c and 0xFF)) shr 8
                sum += lum
                cnt++
                y += stepY
            }
            val avg = if (cnt > 0) sum.toFloat() / cnt else 255f
            if (avg < minAvgLum) {
                minAvgLum = avg
                bestX = x
            }
        }
        return bestX
    }

    private fun compressJpeg(bmp: Bitmap, quality: Int): ByteArray =
        ByteArrayOutputStream().use { baos ->
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            baos.toByteArray()
        }

    suspend fun applyProfileToDocument(
        documentId: String,
        profile: EnhancementProfile,
        onProgress: ((completed: Int, total: Int) -> Unit)? = null
    ): Int {
        val pages = repository.getPages(documentId)
        val total = pages.size
        var updatedCount = 0
        pages.forEachIndexed { idx, page ->
            processPage(
                pageId = page.id,
                profile = profile,
                extraRotationDegrees = page.rotationDegrees,
                skipAutoRedetect = page.processedPath != null
            )
            updatedCount++
            onProgress?.invoke(idx + 1, total)
        }
        return updatedCount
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
                rotationDegrees = 0,
                enhancementProfile = EnhancementProfile.ORIGINAL_COLOR,
                processingStatus = ProcessingStage.READY_FOR_REVIEW
            )
            repository.updatePage(reset)
            reset
        }
    }
}
