package com.pagesnap.scanner.core.export

import android.graphics.Bitmap
import com.pagesnap.scanner.core.common.AppError
import com.pagesnap.scanner.core.common.ExifBitmapDecoder
import com.pagesnap.scanner.core.data.model.Page
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Generates a standards-compliant Original-Layout OOXML (.docx) file
 * embedding each scanned page image upright and sized to the selected Word page dimensions.
 */
object DocxExporter {

    private const val EMU_PER_POINT = 12700L

    fun exportOriginalLayout(
        pages: List<Page>,
        options: ExportOptions,
        outputFile: File
    ) {
        if (pages.isEmpty()) {
            throw AppError.FileWriteFailed("Cannot export DOCX with zero pages.")
        }

        val pageWidthPt = options.paperSize.widthPt
        val pageHeightPt = options.paperSize.heightPt
        val pageWTwips = (pageWidthPt * 20).toInt()
        val pageHTwips = (pageHeightPt * 20).toInt()
        val marginTwips = 360 // 0.25 in narrow margin
        val availWPt = pageWidthPt - 36f
        val availHPt = pageHeightPt - 36f

        val relsXml = StringBuilder()
        relsXml.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        relsXml.append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")

        val docBody = StringBuilder()
        docBody.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        docBody.append(
            """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" """ +
                """xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" """ +
                """xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" """ +
                """xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" """ +
                """xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"><w:body>"""
        )

        ZipOutputStream(BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024)).use { zip ->
            fun putTextEntry(path: String, content: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }

            putTextEntry(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
                    """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""" +
                    """<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""" +
                    """<Default Extension="xml" ContentType="application/xml"/>""" +
                    """<Default Extension="jpg" ContentType="image/jpeg"/>""" +
                    """<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>""" +
                    """</Types>"""
            )

            putTextEntry(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
                    """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
                    """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>""" +
                    """</Relationships>"""
            )

            pages.forEachIndexed { idx, page ->
                val pageNum = idx + 1
                val relId = "rId$pageNum"
                val mediaName = "media/page_$pageNum.jpg"

                val usingOriginal = page.processedPath == null
                val srcFile = File(page.processedPath ?: page.originalPath)
                if (!srcFile.exists() || srcFile.length() == 0L) {
                    throw AppError.EmptyOrCorruptImage("Missing page image for DOCX at index $idx.")
                }

                val (imgW, imgH, jpgBytes) = decodeAndCompressJpeg(
                    file = srcFile,
                    maxLongSide = options.maxLongSidePx.coerceIn(420, 2400),
                    quality = options.jpegQuality.coerceIn(18, 96),
                    extraRotation = if (usingOriginal) page.rotationDegrees else 0,
                    watermarkText = options.watermarkText
                )
                zip.putNextEntry(ZipEntry("word/$mediaName"))
                zip.write(jpgBytes)
                zip.closeEntry()

                relsXml.append(
                    """<Relationship Id="$relId" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="$mediaName"/>"""
                )

                val scale = min(availWPt / max(1, imgW), availHPt / max(1, imgH))
                val cx = (imgW * scale * EMU_PER_POINT).toLong()
                val cy = (imgH * scale * EMU_PER_POINT).toLong()

                docBody.append("<w:p><w:r><w:drawing>")
                docBody.append("""<wp:inline distT="0" distB="0" distL="0" distR="0">""")
                docBody.append("""<wp:extent cx="$cx" cy="$cy"/>""")
                docBody.append("""<wp:docPr id="$pageNum" name="Page $pageNum"/>""")
                docBody.append("""<a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture">""")
                docBody.append("""<pic:pic><pic:nvPicPr><pic:cNvPr id="$pageNum" name="page_$pageNum.jpg"/><pic:cNvPicPr/></pic:nvPicPr>""")
                docBody.append("""<pic:blipFill><a:blip r:embed="$relId"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>""")
                docBody.append("""<pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="$cx" cy="$cy"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr>""")
                docBody.append("</pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>")

                if (idx < pages.lastIndex) {
                    docBody.append("""<w:p><w:r><w:br w:type="page"/></w:r></w:p>""")
                }
            }

            relsXml.append("</Relationships>")
            docBody.append(
                """<w:sectPr><w:pgSz w:w="$pageWTwips" w:h="$pageHTwips"/>""" +
                    """<w:pgMar w:top="$marginTwips" w:right="$marginTwips" w:bottom="$marginTwips" w:left="$marginTwips"/>""" +
                    """</w:sectPr></w:body></w:document>"""
            )

            putTextEntry("word/_rels/document.xml.rels", relsXml.toString())
            putTextEntry("word/document.xml", docBody.toString())
            zip.flush()
        }
    }

    private fun decodeAndCompressJpeg(
        file: File,
        maxLongSide: Int,
        quality: Int,
        extraRotation: Int,
        watermarkText: String?
    ): Triple<Int, Int, ByteArray> {
        val raw = ExifBitmapDecoder.decodeUprightBounded(
            file = file,
            maxLongSide = maxLongSide,
            extraRotationDegrees = extraRotation
        ) ?: throw AppError.EmptyOrCorruptImage("Failed to decode bitmap for DOCX export.")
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
            Triple(finalBmp.width, finalBmp.height, baos.toByteArray())
        } finally {
            finalBmp.recycle()
        }
    }
}
