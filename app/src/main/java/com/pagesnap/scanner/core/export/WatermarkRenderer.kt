package com.pagesnap.scanner.core.export

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.max

/**
 * Draws a crisp, translucent repeating diagonal privacy watermark onto exported page bitmaps
 * (never alters the immutable original stored on disk).
 */
object WatermarkRenderer {

    fun applyDiagonalWatermark(source: Bitmap, rawText: String): Bitmap {
        val text = rawText.trim()
        if (text.isEmpty()) return source

        val out = if (source.isMutable && source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            source.copy(Bitmap.Config.ARGB_8888, true)
        }

        val w = out.width.toFloat()
        val h = out.height.toFloat()
        val minDim = max(1f, minOf(w, h))

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(62, 180, 28, 28) // Subtle crimson-gray tint readable on white & color pages
            textSize = (minDim * 0.045f).coerceIn(18f, 72f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }

        val canvas = Canvas(out)
        canvas.save()
        canvas.rotate(-32f, w * 0.5f, h * 0.5f)

        val stepY = (paint.textSize * 4.2f).coerceAtLeast(110f)
        val stepX = (paint.measureText(text) + paint.textSize * 3.0f).coerceAtLeast(260f)

        var y = -h * 0.5f
        var rowIndex = 0
        while (y <= h * 1.5f) {
            val stagger = if (rowIndex % 2 == 0) 0f else stepX * 0.5f
            var x = -w * 0.5f + stagger
            while (x <= w * 1.5f) {
                canvas.drawText(text, x, y, paint)
                x += stepX
            }
            y += stepY
            rowIndex++
        }
        canvas.restore()
        return out
    }
}
