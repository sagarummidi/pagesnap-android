package com.pagesnap.scanner.core.vision

import com.pagesnap.scanner.core.data.model.OcrBlock
import com.pagesnap.scanner.core.data.model.Page
import com.pagesnap.scanner.core.data.model.QualityFlag

enum class IntegrityIssueType {
    MISSING_PAGE_GAP,
    OUT_OF_ORDER,
    DUPLICATE_CONTENT,
    BLANK_PAGE,
    QUALITY_WARNING
}

data class IntegrityIssue(
    val type: IntegrityIssueType,
    val title: String,
    val detail: String,
    val targetPageId: String,
    val pageIndex: Int
)

data class DetectedChapter(
    val title: String,
    val pageId: String,
    val pageIndex: Int
)

data class BookIntegrityReport(
    val totalPages: Int,
    val ocrCoveredPages: Int,
    val qualityScore: Int, // 0..100
    val detectedPrintedNumbers: Map<Int, Int>, // 0-based pageIndex -> printed page number
    val issues: List<IntegrityIssue>,
    val chapters: List<DetectedChapter>
)

/**
 * Offline Book Integrity & Completeness Intelligence engine.
 * Analyzes scanned pages and OCR blocks to detect:
 *  - Printed page numbers, missing-page gaps, and out-of-order sequences
 *  - Duplicate page content (via normalized OCR token Jaccard similarity)
 *  - Possible blank pages and quality-flagged bad pages needing retake
 *  - Automatic chapter / section headings for direct navigation
 */
object BookIntegrityAnalyzer {

    private val pageNumRegex = Regex("""^(?:page\s*|p\.?\s*|[-—–•|]\s*)?(\d{1,4})(?:\s*[-—–•|])?$""", RegexOption.IGNORE_CASE)
    private val chapterPrefixRegex = Regex("""^(?:chapter|unit|part|section|lesson|module)\s+[\dIVX]+.*""", RegexOption.IGNORE_CASE)

    fun analyze(
        pages: List<Page>,
        ocrByPage: Map<String, List<OcrBlock>>
    ): BookIntegrityReport {
        if (pages.isEmpty()) {
            return BookIntegrityReport(
                totalPages = 0,
                ocrCoveredPages = 0,
                qualityScore = 100,
                detectedPrintedNumbers = emptyMap(),
                issues = emptyList(),
                chapters = emptyList()
            )
        }

        val issues = mutableListOf<IntegrityIssue>()
        val printedNumbers = linkedMapOf<Int, Int>()
        val chapters = mutableListOf<DetectedChapter>()
        val pageTokenSets = mutableListOf<Pair<Page, Set<String>>>()

        var ocrCoveredPages = 0
        var qualityPenalty = 0

        for ((idx, page) in pages.withIndex()) {
            val blocks = ocrByPage[page.id].orEmpty().sortedBy { it.readingOrder }
            if (blocks.isNotEmpty()) {
                ocrCoveredPages++
            }

            // 1. Quality flags check (blur, low light, clipped, shadow)
            if (page.qualityFlags.isNotEmpty()) {
                val labels = page.qualityFlags.joinToString(", ") { flagLabel(it) }
                issues += IntegrityIssue(
                    type = IntegrityIssueType.QUALITY_WARNING,
                    title = "Page ${idx + 1} needs review",
                    detail = "Flagged for $labels — tap to inspect or retake.",
                    targetPageId = page.id,
                    pageIndex = idx
                )
                qualityPenalty += 8
            }

            // 2. Printed page number extraction from top/bottom blocks
            val printedNum = extractPrintedPageNumber(blocks)
            if (printedNum != null) {
                printedNumbers[idx] = printedNum
            }

            // 3. Automatic chapter / heading detection
            val heading = detectChapterHeading(blocks)
            if (heading != null) {
                chapters += DetectedChapter(
                    title = heading,
                    pageId = page.id,
                    pageIndex = idx
                )
            }

            // 4. Tokenize for duplicate detection & blank-page detection
            val fullText = blocks.joinToString(" ") { it.text }.trim()
            val tokens = tokenize(fullText)
            if (blocks.isNotEmpty() && fullText.length < 4) {
                issues += IntegrityIssue(
                    type = IntegrityIssueType.BLANK_PAGE,
                    title = "Page ${idx + 1} looks blank",
                    detail = "Almost no readable text was detected on this page.",
                    targetPageId = page.id,
                    pageIndex = idx
                )
                qualityPenalty += 6
            }
            if (tokens.size >= 8) {
                pageTokenSets += page to tokens
            }
        }

        // 5. Missing page gap & out-of-order sequence detection
        val orderedDetected = printedNumbers.entries.toList()
        for (i in 1 until orderedDetected.size) {
            val (prevIdx, prevNum) = orderedDetected[i - 1]
            val (currIdx, currNum) = orderedDetected[i]
            val indexStep = currIdx - prevIdx
            val expectedNum = prevNum + indexStep
            val currPage = pages[currIdx]

            if (currNum <= prevNum) {
                issues += IntegrityIssue(
                    type = IntegrityIssueType.OUT_OF_ORDER,
                    title = "Page ${currIdx + 1} may be out of order",
                    detail = "Printed page $currNum appears after printed page $prevNum.",
                    targetPageId = currPage.id,
                    pageIndex = currIdx
                )
                qualityPenalty += 10
            } else if (currNum > expectedNum && (currNum - expectedNum) <= 25) {
                val missingList = (expectedNum until currNum).toList()
                val missingPreview = if (missingList.size <= 4) {
                    missingList.joinToString(", ")
                } else {
                    "${missingList.first()}–${missingList.last()} (${missingList.size} pages)"
                }
                issues += IntegrityIssue(
                    type = IntegrityIssueType.MISSING_PAGE_GAP,
                    title = "Possible missing page(s): $missingPreview",
                    detail = "Jumped from printed page $prevNum (scan #${prevIdx + 1}) to $currNum (scan #${currIdx + 1}).",
                    targetPageId = currPage.id,
                    pageIndex = currIdx
                )
                qualityPenalty += 12
            }
        }

        // 6. Duplicate content detection via Jaccard token similarity
        val flaggedDuplicateIds = mutableSetOf<String>()
        for (i in pageTokenSets.indices) {
            val (pageA, tokensA) = pageTokenSets[i]
            for (j in (i + 1) until pageTokenSets.size) {
                val (pageB, tokensB) = pageTokenSets[j]
                if (pageB.id in flaggedDuplicateIds) continue
                val sim = jaccardSimilarity(tokensA, tokensB)
                if (sim >= 0.72f) {
                    flaggedDuplicateIds += pageB.id
                    issues += IntegrityIssue(
                        type = IntegrityIssueType.DUPLICATE_CONTENT,
                        title = "Page ${pageB.pageIndex + 1} duplicates Page ${pageA.pageIndex + 1}",
                        detail = "${(sim * 100).toInt()}% matching text content — tap to inspect or delete.",
                        targetPageId = pageB.id,
                        pageIndex = pageB.pageIndex
                    )
                    qualityPenalty += 10
                }
            }
        }

        val score = (100 - qualityPenalty).coerceIn(15, 100)
        return BookIntegrityReport(
            totalPages = pages.size,
            ocrCoveredPages = ocrCoveredPages,
            qualityScore = score,
            detectedPrintedNumbers = printedNumbers,
            issues = issues,
            chapters = chapters
        )
    }

    internal fun extractPrintedPageNumber(blocks: List<OcrBlock>): Int? {
        if (blocks.isEmpty()) return null
        // Check header (top 18%) and footer (bottom 18%) blocks first, then first/last block
        val edgeCandidates = blocks.filter { block ->
            val parts = block.boundingBox.split(",").mapNotNull { it.toFloatOrNull() }
            if (parts.size == 4) {
                val top = parts[1]
                val bottom = parts[3]
                top <= 0.18f || bottom >= 0.82f
            } else {
                false
            }
        }.ifEmpty { listOf(blocks.first(), blocks.last()).distinct() }

        for (block in edgeCandidates) {
            val lines = block.text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            for (line in lines) {
                val match = pageNumRegex.matchEntire(line) ?: continue
                val num = match.groupValues[1].toIntOrNull() ?: continue
                if (num in 1..4000) return num
            }
        }
        return null
    }

    private fun detectChapterHeading(blocks: List<OcrBlock>): String? {
        val topBlocks = blocks.take(4)
        for (block in topBlocks) {
            val firstLine = block.text.lines().firstOrNull()?.trim().orEmpty()
            if (firstLine.length in 3..70) {
                if (chapterPrefixRegex.matches(firstLine)) {
                    return firstLine
                }
                if (block.blockType == "HEADING" && firstLine.any { it.isLetter() }) {
                    return firstLine
                }
            }
        }
        return null
    }

    internal fun tokenize(text: String): Set<String> {
        return text.lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 3 }
            .toSet()
    }

    internal fun jaccardSimilarity(a: Set<String>, b: Set<String>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        var intersection = 0
        val smaller = if (a.size <= b.size) a else b
        val larger = if (a.size <= b.size) b else a
        for (tok in smaller) {
            if (tok in larger) intersection++
        }
        val union = a.size + b.size - intersection
        return if (union <= 0) 0f else intersection.toFloat() / union.toFloat()
    }

    private fun flagLabel(flag: QualityFlag): String = when (flag) {
        QualityFlag.BLURRY -> "blur"
        QualityFlag.LOW_LIGHT -> "low light"
        QualityFlag.CLIPPED -> "clipped edge"
        QualityFlag.OCCLUDED -> "obstruction"
        QualityFlag.EXCESSIVE_SHADOW -> "shadow"
        QualityFlag.LOW_CORNER_CONFIDENCE -> "uncertain crop"
    }
}
