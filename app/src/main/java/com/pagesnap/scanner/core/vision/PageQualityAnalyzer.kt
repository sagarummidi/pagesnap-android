package com.pagesnap.scanner.core.vision

import android.graphics.Bitmap
import com.pagesnap.scanner.core.data.model.QualityFlag
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Post-capture quality analyzer producing actionable QualityFlags
 * (blur, low light, excessive shadow gradient) on a small downsampled copy.
 */
object PageQualityAnalyzer {

    fun analyze(bitmap: Bitmap, existingFlags: Set<QualityFlag> = emptySet()): Set<QualityFlag> {
        val flags = existingFlags.toMutableSet()
        val targetW = min(200, bitmap.width)
        val targetH = max(32, (bitmap.height * targetW) / max(1, bitmap.width))
        val small = if (bitmap.width > targetW) {
            Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        } else {
            bitmap
        }

        try {
            val w = small.width
            val h = small.height
            val pixels = IntArray(w * h)
            small.getPixels(pixels, 0, w, 0, 0, w, h)
            val lum = IntArray(w * h)
            var sum = 0L
            for (i in pixels.indices) {
                val c = pixels[i]
                val y = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                lum[i] = y
                sum += y
            }

            val mean = sum.toFloat() / max(1, lum.size)
            if (mean < 55f) flags += QualityFlag.LOW_LIGHT

            // Quadrant illumination spread (detects heavy uneven hand/phone shadows)
            val q1 = regionMean(lum, w, 0, 0, w / 2, h / 2)
            val q2 = regionMean(lum, w, w / 2, 0, w, h / 2)
            val q3 = regionMean(lum, w, 0, h / 2, w / 2, h)
            val q4 = regionMean(lum, w, w / 2, h / 2, w, h)
            val spread = maxOf(q1, q2, q3, q4) - minOf(q1, q2, q3, q4)
            if (spread > 68f) flags += QualityFlag.EXCESSIVE_SHADOW

            // Laplacian sharpness check
            var lapSum = 0.0
            var lapSq = 0.0
            var cnt = 0
            for (y in 1 until h - 1 step 2) {
                val row = y * w
                for (x in 1 until w - 1 step 2) {
                    val lap = lum[row + x - 1] + lum[row + x + 1] +
                        lum[row - w + x] + lum[row + w + x] - (4 * lum[row + x])
                    lapSum += lap
                    lapSq += lap.toDouble() * lap.toDouble()
                    cnt++
                }
            }
            if (cnt > 1) {
                val lapMean = lapSum / cnt
                val variance = (lapSq / cnt) - lapMean * lapMean
                if (variance < 16.0) flags += QualityFlag.BLURRY
            }
        } finally {
            if (small !== bitmap) small.recycle()
        }

        return flags
    }

    private fun regionMean(lum: IntArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int): Float {
        var sum = 0L
        var cnt = 0
        for (y in y0 until y1) {
            val row = y * w
            for (x in x0 until x1) {
                sum += lum[row + x]
                cnt++
            }
        }
        return if (cnt == 0) 0f else sum.toFloat() / cnt
    }
}
