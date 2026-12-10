package com.pagesnap.scanner.core.ocr

import com.pagesnap.scanner.core.common.AppError
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.common.ErrorCode
import com.pagesnap.scanner.core.common.ProcessingStage
import com.pagesnap.scanner.core.common.SafeLogger
import com.pagesnap.scanner.core.data.model.OcrBlock
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Bounded sequential on-device OCR runner.
 * Persists OcrBlocks to Room without ever modifying original/processed images or logging text.
 */
class OcrPipeline(
    private val engine: OcrEngine,
    private val repository: DocumentRepository,
    private val dispatchers: DispatcherProvider
) {
    private val ocrMutex = Mutex()

    suspend fun recognizePage(
        pageId: String,
        languageOptions: List<String> = listOf("en")
    ): OcrResult = ocrMutex.withLock {
        withContext(dispatchers.io) {
            val page = repository.getPage(pageId)
                ?: throw AppError.FileWriteFailed("Page not found for OCR: $pageId")
            val sourcePath = page.processedPath ?: page.originalPath

            repository.updatePage(page.copy(processingStatus = ProcessingStage.OCR_PENDING))

            try {
                val result = engine.recognize(sourcePath, languageOptions)
                val blocks = result.blocks.map { block ->
                    OcrBlock(
                        id = UUID.randomUUID().toString(),
                        pageId = pageId,
                        text = block.text,
                        blockType = block.blockType.name,
                        boundingBox = block.boundingBoxNormalized,
                        confidence = block.confidence,
                        readingOrder = block.readingOrder
                    )
                }
                repository.replaceOcrBlocks(pageId, blocks)
                repository.updatePage(page.copy(processingStatus = ProcessingStage.OCR_COMPLETE))
                SafeLogger.info(
                    "OcrPipeline",
                    "ocr_complete",
                    mapOf("blocks" to blocks.size, "lowConfidence" to result.lowConfidenceCount)
                )
                result
            } catch (e: Exception) {
                repository.updatePage(page.copy(processingStatus = ProcessingStage.FAILED_RETRYABLE))
                SafeLogger.error("OcrPipeline", "ocr_failed", ErrorCode.UNKNOWN, e)
                throw e
            }
        }
    }

    suspend fun recognizeDocument(
        documentId: String,
        languageOptions: List<String> = listOf("en")
    ): Int {
        val pages = repository.getPages(documentId)
        var succeeded = 0
        for (page in pages) {
            runCatching {
                recognizePage(page.id, languageOptions)
                succeeded++
            }
        }
        return succeeded
    }
}
