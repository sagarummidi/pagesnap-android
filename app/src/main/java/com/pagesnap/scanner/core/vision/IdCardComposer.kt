package com.pagesnap.scanner.core.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.pagesnap.scanner.core.common.ExifBitmapDecoder
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.min

/**
 * Composites Front and Back sides of an ID card (Aadhaar, PAN, Driving License, College ID)
 * cleanly centered onto a single printable A4-proportioned page.
 */
object IdCardComposer {

    fun composeFrontAndBackToA4Jpeg(
        frontFile: File,
        backFile: File,
        outWidth: Int = 1654,
        outHeight: Int = 2339,
        jpegQuality: Int = 92
    ): ByteArray {
        val frontCard = loadAndCropCard(frontFile)
        val backCard = loadAndCropCard(backFile)

        val a4 = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(a4)
            canvas.drawColor(Color.WHITE)

            val padX = outWidth * 0.12f
            val padY = outHeight * 0.08f
            val gapY = outHeight * 0.06f
            val slotW = outWidth - padX * 2f
            val slotH = (outHeight - padY * 2f - gapY) * 0.5f

            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(210, 214, 220)
                style = Paint.Style.STROKE
                strokeWidth = 3f
            }

            if (frontCard != null) {
                val dst = fitRect(frontCard.width, frontCard.height, padX, padY, slotW, slotH)
                canvas.drawBitmap(frontCard, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
                canvas.drawRect(dst, borderPaint)
            }
            if (backCard != null) {
                val dst = fitRect(backCard.width, backCard.height, padX, padY + slotH + gapY, slotW, slotH)
                canvas.drawBitmap(backCard, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
                canvas.drawRect(dst, borderPaint)
            }

            return ByteArrayOutputStream().use { baos ->
                a4.compress(Bitmap.CompressFormat.JPEG, jpegQuality, baos)
                baos.toByteArray()
            }
        } finally {
            frontCard?.recycle()
            backCard?.recycle()
            a4.recycle()
        }
    }

    private fun loadAndCropCard(file: File): Bitmap? {
        val raw = ExifBitmapDecoder.decodeUprightBounded(file = file, maxLongSide = 1400) ?: return null
        val quad = runCatching {
            PageEdgeRefiner.detectAndRefineOnBitmap(bitmap = raw, isSpread = false, priorQuad = null)
        }.getOrNull()
        val cropped = if (quad != null && quad.isConvex() && quad.areaRatio() in 0.12f..0.96f) {
            val warped = PerspectiveWarper.warp(
                source = raw,
                normalizedQuad = quad,
                conservativeMargin = 0.008f,
                maxLongSide = 1280
            )
            if (warped !== raw) raw.recycle()
            warped
        } else {
            raw
        }
        // Keep ID cards horizontal/landscape if captured vertically
        return if (cropped.height > cropped.width * 1.15f) {
            val rotated = ExifBitmapDecoder.rotateBitmapExact(cropped, 90)
            if (rotated !== cropped) cropped.recycle()
            rotated
        } else {
            cropped
        }
    }

    private fun fitRect(srcW: Int, srcH: Int, left: Float, top: Float, maxW: Float, maxH: Float): RectF {
        val scale = min(maxW / srcW.coerceAtLeast(1), maxH / srcH.coerceAtLeast(1))
        val drawW = srcW * scale
        val drawH = srcH * scale
        val x = left + (maxW - drawW) * 0.5f
        val y = top + (maxH - drawH) * 0.5f
        return RectF(x, y, x + drawW, y + drawH)
    }
}
