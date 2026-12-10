package com.pagesnap.scanner.core.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Offline importer for external PDF files (rendered page-by-page via Android's built-in
 * PdfRenderer) and gallery images, converting them into editable PageSnap documents
 * ready for enhancement, OCR, compression, or export to PDF / DOCX / Markdown / TXT.
 */
object DocumentImportHelper {

    suspend fun importUrisIntoDocument(
        context: Context,
        repository: DocumentRepository,
        documentId: String,
        uris: List<Uri>,
        onProgress: ((String) -> Unit)? = null
    ): Int = withContext(Dispatchers.IO) {
        var importedCount = 0
        for (uri in uris) {
            val mime = context.contentResolver.getType(uri).orEmpty().lowercase()
            val name = resolveDisplayName(context, uri).orEmpty()
            val isPdf = mime.contains("pdf") || name.lowercase().endsWith(".pdf")

            if (isPdf) {
                val tmpPdf = File(context.cacheDir, "imp_${System.nanoTime()}.pdf")
                try {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(tmpPdf).use { out -> input.copyTo(out) }
                    }
                    if (tmpPdf.exists() && tmpPdf.length() > 0L) {
                        importedCount += importPdfFile(
                            pdfFile = tmpPdf,
                            repository = repository,
                            documentId = documentId,
                            onPageRendered = { cur, total ->
                                onProgress?.invoke("Importing PDF page $cur/$total...")
                            }
                        )
                    }
                } finally {
                    tmpPdf.delete()
                }
            } else {
                onProgress?.invoke("Importing image ${importedCount + 1}...")
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    repository.importOriginalPage(documentId, stream)
                    importedCount++
                }
            }
        }
        importedCount
    }

    suspend fun importPdfFile(
        pdfFile: File,
        repository: DocumentRepository,
        documentId: String,
        maxLongSidePx: Int = 1800,
        onPageRendered: ((current: Int, total: Int) -> Unit)? = null
    ): Int = withContext(Dispatchers.IO) {
        if (!pdfFile.exists() || pdfFile.length() == 0L) return@withContext 0
        var count = 0
        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val total = renderer.pageCount
                for (i in 0 until total) {
                    onPageRendered?.invoke(i + 1, total)
                    renderer.openPage(i).use { pdfPage ->
                        val baseW = pdfPage.width.coerceAtLeast(1)
                        val baseH = pdfPage.height.coerceAtLeast(1)
                        val targetScale = min(2.2f, maxLongSidePx.toFloat() / max(baseW, baseH).toFloat())
                            .coerceAtLeast(0.5f)
                        val outW = (baseW * targetScale).roundToInt().coerceIn(64, maxLongSidePx)
                        val outH = (baseH * targetScale).roundToInt().coerceIn(64, maxLongSidePx)

                        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                        try {
                            Canvas(bmp).drawColor(Color.WHITE)
                            pdfPage.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val jpgBytes = ByteArrayOutputStream().use { baos ->
                                bmp.compress(Bitmap.CompressFormat.JPEG, 92, baos)
                                baos.toByteArray()
                            }
                            repository.importOriginalPage(
                                documentId = documentId,
                                inputStream = ByteArrayInputStream(jpgBytes)
                            )
                            count++
                        } finally {
                            bmp.recycle()
                        }
                    }
                }
            }
        }
        count
    }

    fun resolveDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()

    fun cleanTitleFromFileName(fileName: String?, fallback: String): String {
        val raw = fileName?.trim().orEmpty()
        if (raw.isEmpty()) return fallback
        val withoutExt = raw.substringBeforeLast('.', raw).trim()
        return withoutExt.ifEmpty { fallback }
    }
}
