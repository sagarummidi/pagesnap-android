package com.pagesnap.scanner.core.ocr

import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.pagesnap.scanner.core.common.AppError
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.common.ExifBitmapDecoder
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * On-device ML Kit Text Recognition adapter (bundled Latin/English model; 100% offline).
 * Decodes EXIF-upright bitmaps, keeps recognized text out of logs, and normalizes boxes to [0f..1f].
 */
class MlKitOcrEngine(
    private val dispatchers: DispatcherProvider
) : OcrEngine {

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    override suspend fun recognize(
        imagePath: String,
        languageOptions: List<String>
    ): OcrResult = withContext(dispatchers.io) {
        val file = File(imagePath)
        if (!file.exists() || file.length() == 0L) {
            throw AppError.EmptyOrCorruptImage("OCR input image is missing or empty.")
        }

        val bitmap = ExifBitmapDecoder.decodeUprightBounded(
            file = file,
            maxLongSide = 2048
        ) ?: throw AppError.EmptyOrCorruptImage("Failed to decode bitmap for OCR.")

        try {
            val w = bitmap.width.toFloat().coerceAtLeast(1f)
            val h = bitmap.height.toFloat().coerceAtLeast(1f)
            val inputImage = InputImage.fromBitmap(bitmap, 0)
            val visionText = recognizer.process(inputImage).await()

            // Sort blocks in single-column top-to-bottom, left-to-right reading order
            val sortedBlocks = visionText.textBlocks.sortedWith(
                compareBy<com.google.mlkit.vision.text.Text.TextBlock> {
                    (it.boundingBox?.top ?: 0) / 24
                }.thenBy {
                    it.boundingBox?.left ?: 0
                }
            )

            val recognized = mutableListOf<RecognizedBlock>()
            var confSum = 0f
            var confCount = 0
            var lowCount = 0

            sortedBlocks.forEachIndexed { idx, block ->
                val rawText = block.text.trim()
                if (rawText.isEmpty()) return@forEachIndexed

                val box = block.boundingBox
                val normLeft = ((box?.left ?: 0) / w).coerceIn(0f, 1f)
                val normTop = ((box?.top ?: 0) / h).coerceIn(0f, 1f)
                val normRight = ((box?.right ?: bitmap.width) / w).coerceIn(0f, 1f)
                val normBottom = ((box?.bottom ?: bitmap.height) / h).coerceIn(0f, 1f)
                val boxStr = String.format(Locale.US, "%.4f,%.4f,%.4f,%.4f", normLeft, normTop, normRight, normBottom)

                val lineConfs = block.lines.mapNotNull { it.confidence }
                val blockConf = if (lineConfs.isNotEmpty()) lineConfs.average().toFloat() else null
                if (blockConf != null) {
                    confSum += blockConf
                    confCount++
                }
                val isLow = BlockStructureClassifier.isLowConfidence(blockConf)
                if (isLow) lowCount++

                val blockType = BlockStructureClassifier.classify(
                    text = rawText,
                    normalizedHeight = (normBottom - normTop).coerceAtLeast(0f),
                    lineCount = block.lines.size.coerceAtLeast(1)
                )

                recognized += RecognizedBlock(
                    text = rawText,
                    blockType = blockType,
                    boundingBoxNormalized = boxStr,
                    confidence = blockConf,
                    readingOrder = idx,
                    isLowConfidence = isLow
                )
            }

            OcrResult(
                blocks = recognized,
                averageConfidence = if (confCount > 0) confSum / confCount else null,
                lowConfidenceCount = lowCount,
                engineName = "mlkit-latin-ondevice"
            )
        } finally {
            bitmap.recycle()
        }
    }
}
