package com.pagesnap.scanner.core.ocr

enum class DocumentBlockType {
    HEADING,
    PARAGRAPH,
    LIST_ITEM,
    TABLE,
    IMAGE_REGION,
    UNKNOWN
}

data class RecognizedBlock(
    val text: String,
    val blockType: DocumentBlockType,
    val boundingBoxNormalized: String, // "left,top,right,bottom" in [0f..1f]
    val confidence: Float?,
    val readingOrder: Int,
    val isLowConfidence: Boolean
)

data class OcrResult(
    val blocks: List<RecognizedBlock>,
    val averageConfidence: Float?,
    val lowConfidenceCount: Int,
    val engineName: String
)

/**
 * Replaceable on-device OCR abstraction isolated from camera and image processing layers.
 */
interface OcrEngine {
    suspend fun recognize(
        imagePath: String,
        languageOptions: List<String> = listOf("en")
    ): OcrResult
}

object BlockStructureClassifier {
    const val LOW_CONFIDENCE_THRESHOLD = 0.70f

    private val listPrefixRegex = Regex("""^([•\-*–—]|\d+[.)]|[a-zA-Z][.)])\s+.*""")

    fun classify(text: String, normalizedHeight: Float, lineCount: Int): DocumentBlockType {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return DocumentBlockType.UNKNOWN
        if (listPrefixRegex.matches(trimmed)) return DocumentBlockType.LIST_ITEM
        if (lineCount == 1 && trimmed.length in 3..80 && normalizedHeight >= 0.032f && !trimmed.endsWith(".")) {
            return DocumentBlockType.HEADING
        }
        return DocumentBlockType.PARAGRAPH
    }

    fun isLowConfidence(confidence: Float?): Boolean =
        confidence != null && confidence < LOW_CONFIDENCE_THRESHOLD
}
