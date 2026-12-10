package com.pagesnap.scanner.core.export

import com.pagesnap.scanner.core.data.model.OcrBlock
import com.pagesnap.scanner.core.data.model.Page
import com.pagesnap.scanner.core.ocr.DocumentBlockType
import java.io.File
import java.nio.charset.StandardCharsets

object TextExporter {

    fun exportPlainText(
        documentTitle: String,
        pages: List<Page>,
        ocrBlocksByPage: Map<String, List<OcrBlock>>,
        outputFile: File
    ) {
        val sb = StringBuilder()
        sb.append(documentTitle).append("\n\n")
        pages.forEachIndexed { idx, page ->
            sb.append("--- Page ${idx + 1} ---\n")
            val blocks = ocrBlocksByPage[page.id].orEmpty()
            if (blocks.isEmpty()) {
                sb.append("[No recognized text on this page]\n\n")
            } else {
                blocks.forEach { sb.append(it.text.trim()).append("\n\n") }
            }
        }
        outputFile.writeText(sb.toString(), StandardCharsets.UTF_8)
    }

    fun exportMarkdown(
        documentTitle: String,
        pages: List<Page>,
        ocrBlocksByPage: Map<String, List<OcrBlock>>,
        outputFile: File
    ) {
        val sb = StringBuilder()
        sb.append("# ").append(documentTitle).append("\n\n")
        pages.forEachIndexed { idx, page ->
            sb.append("<!-- Page ${idx + 1} -->\n")
            val blocks = ocrBlocksByPage[page.id].orEmpty()
            if (blocks.isEmpty()) {
                sb.append("*No recognized text on page ${idx + 1}.*\n\n")
            } else {
                for (block in blocks) {
                    val t = block.text.trim()
                    when (block.blockType) {
                        DocumentBlockType.HEADING.name -> sb.append("## ").append(t).append("\n\n")
                        DocumentBlockType.LIST_ITEM.name -> sb.append("- ").append(t.removePrefix("-").removePrefix("•").trim()).append("\n")
                        else -> sb.append(t).append("\n\n")
                    }
                }
                sb.append("\n")
            }
        }
        outputFile.writeText(sb.toString(), StandardCharsets.UTF_8)
    }
}
