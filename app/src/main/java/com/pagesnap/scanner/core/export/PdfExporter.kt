package com.pagesnap.scanner.core.export

import android.graphics.Bitmap
import com.pagesnap.scanner.core.common.AppError
import com.pagesnap.scanner.core.common.ExifBitmapDecoder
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
 * Streaming PDF 1.4 exporter supporting Image PDF, Searchable PDF (invisible OCR text layer),
 * and optional 128-bit RC4 PDF password protection.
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

        val encryptor = options.pdfPassword?.trim()?.takeIf { it.isNotEmpty() }?.let { pwd ->
            PdfEncryptor(userPassword = pwd)
        }
        val baseObjCount = 3 + pages.size * 3
        val encryptObjId = if (encryptor != null) baseObjCount + 1 else -1
        val totalObjs = if (encryptor != null) baseObjCount + 1 else baseObjCount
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

            writeAscii("%PDF-1.4\n")
            writeBytes(byteArrayOf('%'.code.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), '\n'.code.toByte()))

            xrefOffsets[1] = offset
            writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

            xrefOffsets[2] = offset
            val kids = pages.indices.joinToString(" ") { "${4 + it * 3} 0 R" }
            writeAscii("2 0 obj\n<< /Type /Pages /Kids [$kids] /Count ${pages.size} >>\nendobj\n")

            xrefOffsets[3] = offset
            writeAscii("3 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n")

            pages.forEachIndexed { idx, page ->
                val pageObjId = 4 + idx * 3
                val imgObjId = 5 + idx * 3
                val contentObjId = 6 + idx * 3

                val usingOriginal = page.processedPath == null
                val sourcePath = page.processedPath ?: page.originalPath
                val sourceFile = File(sourcePath)
                if (!sourceFile.exists() || sourceFile.length() == 0L) {
                    throw AppError.EmptyOrCorruptImage("Missing page image for export at index $idx.")
                }

                val encoded = encodeBoundedJpeg(
                    file = sourceFile,
                    maxLongSide = options.maxLongSidePx.coerceIn(420, 2400),
                    quality = options.jpegQuality.coerceIn(18, 96),
                    extraRotation = if (usingOriginal) page.rotationDegrees else 0,
                    watermarkText = options.watermarkText
                )
                val imgW = encoded.width
                val imgH = encoded.height
                val imgPayload = encryptor?.encryptObjectBytes(imgObjId, encoded.bytes) ?: encoded.bytes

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

                xrefOffsets[imgObjId] = offset
                writeAscii(
                    "$imgObjId 0 obj\n" +
                        "<< /Type /XObject /Subtype /Image /Width $imgW /Height $imgH " +
                        "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${imgPayload.size} >>\nstream\n"
                )
                writeBytes(imgPayload)
                writeAscii("\nendstream\nendobj\n")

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
                        streamBuilder.append("BT\n3 Tr\n")
                        for (block in blocks) {
                            val lines = block.text.lines().map { sanitizePdfText(it) }.filter { it.isNotEmpty() }
                            if (lines.isEmpty()) continue
                            val coords = parseNormBox(block.boundingBox)
                            val boxLeft = drawX + coords[0] * drawW
                            val boxTopY = drawY + (1f - coords[1]) * drawH
                            val boxBottomY = drawY + (1f - coords[3]) * drawH
                            val boxH = max(8f, boxTopY - boxBottomY)
                            val lineStep = boxH / lines.size.coerceAtLeast(1)
                            val fontSize = (lineStep * 0.72f).coerceIn(6.5f, 22f)

                            lines.forEachIndexed { lineIdx, lineText ->
                                val yPos = (boxTopY - lineStep * (lineIdx + 0.85f)).coerceAtLeast(drawY)
                                streamBuilder.append(
                                    String.format(
                                        Locale.US,
                                        "/F1 %.1f Tf 1 0 0 1 %.2f %.2f Tm (%s) Tj\n",
                                        fontSize, boxLeft, yPos, lineText
                                    )
                                )
                                embeddedAnyOcrText = true
                            }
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

                val rawStreamBytes = streamBuilder.toString().toByteArray(StandardCharsets.ISO_8859_1)
                val streamPayload = encryptor?.encryptObjectBytes(contentObjId, rawStreamBytes) ?: rawStreamBytes
                xrefOffsets[contentObjId] = offset
                writeAscii("$contentObjId 0 obj\n<< /Length ${streamPayload.size} >>\nstream\n")
                writeBytes(streamPayload)
                writeAscii("\nendstream\nendobj\n")
            }

            if (encryptor != null) {
                xrefOffsets[encryptObjId] = offset
                writeAscii(
                    "$encryptObjId 0 obj\n" +
                        "<< /Filter /Standard /V 2 /R 3 /Length 128 /P ${encryptor.permissions} " +
                        "/O <${encryptor.ownerKeyHex()}> /U <${encryptor.userKeyHex()}> >>\nendobj\n"
                )
            }

            val xrefStart = offset
            writeAscii("xref\n0 ${totalObjs + 1}\n0000000000 65535 f \n")
            for (i in 1..totalObjs) {
                writeAscii(String.format(Locale.US, "%010d 00000 n \n", xrefOffsets[i]))
            }
            if (encryptor != null) {
                val idHex = encryptor.fileIdHex()
                writeAscii(
                    "trailer\n<< /Size ${totalObjs + 1} /Root 1 0 R /Encrypt $encryptObjId 0 R /ID [<$idHex> <$idHex>] >>\n" +
                        "startxref\n$xrefStart\n%%EOF\n"
                )
            } else {
                writeAscii("trailer\n<< /Size ${totalObjs + 1} /Root 1 0 R >>\nstartxref\n$xrefStart\n%%EOF\n")
            }
            out.flush()
        }
        return embeddedAnyOcrText
    }

    private data class EncodedJpeg(val width: Int, val height: Int, val bytes: ByteArray)

    private fun encodeBoundedJpeg(file: File, maxLongSide: Int, quality: Int, extraRotation: Int, watermarkText: String?): EncodedJpeg {
        val raw = ExifBitmapDecoder.decodeUprightBounded(
            file = file,
            maxLongSide = maxLongSide,
            extraRotationDegrees = extraRotation
        ) ?: throw AppError.EmptyOrCorruptImage("Failed to decode bitmap for PDF export.")
        val longSide = max(raw.width, raw.height)
        val bmp = if (longSide > maxLongSide) {
            val ratio = maxLongSide.toFloat() / longSide.toFloat()
            val nw = (raw.width * ratio).toInt().coerceAtLeast(1)
            val nh = (raw.height * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(raw, nw, nh, true).also { if (it !== raw) raw.recycle() }
        } else {
            raw
        }

        val finalBmp = if (!watermarkText.isNullOrBlank()) {
            WatermarkRenderer.applyDiagonalWatermark(bmp, watermarkText).also { if (it !== bmp) bmp.recycle() }
        } else {
            bmp
        }
        return try {
            val baos = ByteArrayOutputStream()
            finalBmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            EncodedJpeg(finalBmp.width, finalBmp.height, baos.toByteArray())
        } finally {
            finalBmp.recycle()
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
