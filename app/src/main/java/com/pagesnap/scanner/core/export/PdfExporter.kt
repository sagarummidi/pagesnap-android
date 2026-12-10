package com.pagesnap.scanner.core.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.pagesnap.scanner.core.common.AppError
import com.pagesnap.scanner.core.data.model.OcrBlock
import com.pagesnap.scanner.core.data.model.Page
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Streaming PDF 1.4 exporter supporting both Image PDF and Searchable PDF (invisible aligned OCR text layer).
 * Processes one page at a time to keep memory O(1) even on 200+ page books.
 */
object PdfExporter {

    fun export(
        pages: List<Page>,
        ocrBlocksByPage: Map<String, List<OcrBlock>>,
        options: ExportOptions,
        includeSearchableText: Boolean,
        outputFile: File
    ): Boolean {
        if (pages.isEmpty()) {
            throw AppError.FileWriteFailed("Cannot export PDF with zero pages.")
        }

        // Object layout:
        // 1: Catalog
        // 2: Pages
        // 3: Standard Type1 Helvetica font (used for invisible OCR layer & optional page numbers)
        // Per page i (0..N-1):
        //   4 + i*3 : Page object
        //   5 + i*3 : Image XObject (/Im0)
        //   6 + i*3 : Content stream
        val totalObjs = 3 + pages.size * 3
        val xrefOffsets = LongArray(totalObjs + 1)
        var offset = 0L
        var embeddedAnyOcrText = false

        BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
            fun writeAscii(s: String) {
                val b = s.toByteArray(StandardCharsets.ISO_8859_1)
                out.write(b)
                offset += b.size
            }

            fun writeBytes(b: ByteArray) {
                out.write(b)
                offset += b.size
            }

            // PDF Header + binary marker
            writeAscii("%PDF-1.4\n")
            writeBytes(byteArrayOf('%'.code.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), '\n'.code.toByte()))

            // Obj 1: Catalog
            xrefOffsets[1] = offset
            writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

            // Obj 2: Pages
            xrefOffsets[2] = offset
            val kids = pages.indices.joinToString(" ") { "${4 + it * 3} 0 R" }
            writeAscii("2 0 obj\n<< /Type /Pages /Kids [$kids] /Count ${pages.size} >>\nendobj\n")

            // Obj 3: Built-in Type1 Helvetica font
            xrefOffsets[3] = offset
            writeAscii("3 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n")

            pages.forEachIndexed { idx, page ->
                val pageObjId = 4 + idx * 3
                val imgObjId = 5 + idx * 3
                val contentObjId = 6 + idx * 3

                val sourcePath = page.processedPath ?: page.originalPath
                val sourceFile = File(sourcePath)
                if (!sourceFile.exists() || sourceFile.length() == 0L) {
                    throw AppError.EmptyOrCorruptImage("Missing page image for export at index $idx.")
                }

                val encoded = encodeBoundedJpeg(sourceFile, maxLongSide = 2048, quality = options.jpegQuality.coerceIn(50, 96))
                val imgW = encoded.width
                val imgH = encoded.height

                var pdfW: Float
                var pdfH: Float
                when (options.paperSize) {
                    PaperSize.A4 -> { pdfW = PaperSize.A4.widthPt; pdfH = PaperSize.A4.heightPt }
                    PaperSize.LETTER -> { pdfW = PaperSize.LETTER.widthPt; pdfH = PaperSize.LETTER.heightPt }
                    PaperSize.FIT_TO_PAGE -> {
                        pdfW = 595.28f
                        pdfH = max(200f, (imgH.toFloat() / max(1, imgW)) * pdfW)
                    }
                }
                if (options.paperSize != PaperSize.FIT_TO_PAGE && imgW > imgH * 1.15f) {
                    val tmp = pdfW; pdfW = pdfH; pdfH = tmp
                }

                val scale = min(pdfW / max(1, imgW), pdfH / max(1, imgH))
                val drawW = imgW * scale
                val drawH = imgH * scale
                val drawX = (pdfW - drawW) * 0.5f
                val drawY = (pdfH - drawH) * 0.5f

                // Obj: Page
                xrefOffsets[pageObjId] = offset
                writeAscii(
                    String.format(
                        Locale.US,
                        "%d 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %.2f %.2f] " +
                            "/Resources << /XObject << /Im0 %d 0 R >> /Font << /F1 3 0 R >> >> " +
                            "/Contents %d 0 R >>\nendobj\n",
                        pageObjId, pdfW, pdfH, imgObjId, contentObjId
                    )
                )

                // Obj: Image XObject
                xrefOffsets[imgObjId] = offset
                writeAscii(
                    "$imgObjId 0 obj\n" +
                        "<< /Type /XObject /Subtype /Image /Width $imgW /Height $imgH " +
                        "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${encoded.bytes.size} >>\nstream\n"
                )
                writeBytes(encoded.bytes)
                writeAscii("\nendstream\nendobj\n")

                // Build content stream: draw image + optional invisible OCR layer + optional page number
                val streamBuilder = StringBuilder()
                streamBuilder.append(
                    String.format(
                        Locale.US,
                        "q %.2f 0 0 %.2f %.2f %.2f cm /Im0 Do Q\n",
                        drawW, drawH, drawX, drawY
                    )
                )

                if (includeSearchableText) {
                    val blocks = ocrBlocksByPage[page.id].orEmpty()
                    if (blocks.isNotEmpty()) {
                        streamBuilder.append("BT\n3 Tr\n") // Rendering mode 3 = invisible selectable text
                        for (block in blocks) {
                            val clean = sanitizePdfText(block.text)
                            if (clean.isEmpty()) continue
                            val coords = parseNormBox(block.boundingBox)
                            val boxLeft = drawX + coords[0] * drawW
                            val boxBottom = drawY + (1f - coords[3]) * drawH
                            val boxH = max(8f, (coords[3] - coords[1]) * drawH)
                            val fontSize = (boxH * 0.65f).coerceIn(7f, 24f)
                            streamBuilder.append(
                                String.format(
                                    Locale.US,
                                    "/F1 %.1f Tf 1 0 0 1 %.2f %.2f Tm (%s) Tj\n",
                                    fontSize, boxLeft, boxBottom, clean
                                )
                            )
                            embeddedAnyOcrText = true
                        }
                        streamBuilder.append("ET\n")
                    }
                }

                if (options.includePageNumbers) {
                    val label = "${idx + 1} / ${pages.size}"
                    streamBuilder.append(
                        String.format(
                            Locale.US,
                            "BT 0 Tr 0.35 g /F1 9 Tf 1 0 0 1 %.2f 14 Tm (%s) Tj ET\n",
                            pdfW * 0.5f - 14f, label
                        )
                    )
                }

                val streamBytes = streamBuilder.toString().toByteArray(StandardCharsets.ISO_8859_1)
                xrefOffsets[contentObjId] = offset
                writeAscii("$contentObjId 0 obj\n<< /Length ${streamBytes.size} >>\nstream\n")
                writeBytes(streamBytes)
                writeAscii("endstream\nendobj\n")
            }

            // Cross-reference table
            val xrefStart = offset
            writeAscii("xref\n0 ${totalObjs + 1}\n0000000000 65535 f \n")
            for (i in 1..totalObjs) {
                writeAscii(String.format(Locale.US, "%010d 00000 n \n", xrefOffsets[i]))
            }
            writeAscii("trailer\n<< /Size ${totalObjs + 1} /Root 1 0 R >>\nstartxref\n$xrefStart\n%%EOF\n")
            out.flush()
        }
        return embeddedAnyOcrText
    }

    private data class EncodedJpeg(val width: Int, val height: Int, val bytes: ByteArray)

    private fun encodeBoundedJpeg(file: File, maxLongSide: Int, quality: Int): EncodedJpeg {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val maxDim = max(bounds.outWidth, bounds.outHeight)
        if (maxDim <= 0) throw AppError.EmptyOrCorruptImage("Corrupt page image during PDF export.")

        var sample = 1
        while (maxDim / (sample * 2) >= maxLongSide) sample *= 2

        val bmp = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: throw AppError.EmptyOrCorruptImage("Failed to decode bitmap for PDF export.")

        return try {
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            EncodedJpeg(bmp.width, bmp.height, baos.toByteArray())
        } finally {
            bmp.recycle()
        }
    }

    private fun parseNormBox(raw: String): FloatArray {
        val vals = raw.split(",").mapNotNull { it.trim().toFloatOrNull() }
        return if (vals.size == 4) {
            floatArrayOf(
                vals[0].coerceIn(0f, 1f),
                vals[1].coerceIn(0f, 1f),
                vals[2].coerceIn(0f, 1f),
                vals[3].coerceIn(0f, 1f)
            )
        } else {
            floatArrayOf(0.05f, 0.05f, 0.95f, 0.12f)
        }
    }

    private fun sanitizePdfText(text: String): String {
        val sb = StringBuilder()
        for (ch in text) {
            val c = when {
                ch == '\n' || ch == '\r' || ch == '\t' -> ' '
                ch.code in 32..126 -> ch
                else -> ' '
            }
            when (c) {
                '\\' -> sb.append("\\\\")
                '(' -> sb.append("\\(")
                ')' -> sb.append("\\)")
                else -> sb.append(c)
            }
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }
}
