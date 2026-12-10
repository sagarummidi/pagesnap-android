package com.pagesnap.scanner.core.vision

import android.graphics.Bitmap
import com.pagesnap.scanner.core.data.model.EnhancementProfile
import kotlin.math.max
import kotlin.math.min

/**
 * Conventional, deterministic document image enhancement profiles (zero AI/ML).
 * Preserves original ink, diagrams, and pencil strokes without inventing content.
 */
object ImageEnhancer {

    fun enhance(source: Bitmap, profile: EnhancementProfile): Bitmap {
        val w = source.width
        val h = source.height
        val n = w * h
        val pixels = IntArray(n)
        source.getPixels(pixels, 0, w, 0, 0, w, h)

        when (profile) {
            EnhancementProfile.ORIGINAL_COLOR -> applyOriginalColor(pixels)
            EnhancementProfile.BOOK_CLEAN -> applyBookShadowAndGutterClean(pixels, w, h)
            EnhancementProfile.GRAYSCALE -> applyGrayscale(pixels, w, h)
            EnhancementProfile.BLACK_AND_WHITE -> applyAdaptiveBlackAndWhite(pixels, w, h)
            EnhancementProfile.NOTES -> applyNotesIlluminationFix(pixels, w, h)
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    /**
     * Gentle gray-world white-point normalization that preserves natural paper and color diagrams.
     */
    private fun applyOriginalColor(pixels: IntArray) {
        val histR = IntArray(256)
        val histG = IntArray(256)
        val histB = IntArray(256)
        for (c in pixels) {
            histR[(c shr 16) and 0xFF]++
            histG[(c shr 8) and 0xFF]++
            histB[c and 0xFF]++
        }
        val n = pixels.size
        val p95R = percentile(histR, n, 0.95f).coerceAtLeast(140)
        val p95G = percentile(histG, n, 0.95f).coerceAtLeast(140)
        val p95B = percentile(histB, n, 0.95f).coerceAtLeast(140)

        // Conservative 55% pull toward neutral white so colored paper/diagrams stay true
        val scaleR = 1f + ((248f / p95R) - 1f) * 0.55f
        val scaleG = 1f + ((248f / p95G) - 1f) * 0.55f
        val scaleB = 1f + ((248f / p95B) - 1f) * 0.55f

        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (((c shr 16) and 0xFF) * scaleR).toInt().coerceIn(0, 255)
            val g = (((c shr 8) and 0xFF) * scaleG).toInt().coerceIn(0, 255)
            val b = ((c and 0xFF) * scaleB).toInt().coerceIn(0, 255)
            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    /**
     * Adaptive Book Shadow, Gutter & Uneven Lighting Cleaner + Mild Text Clarity Boost.
     * Uses O(W*H) per-channel integral-image background estimation to divide out spine/hand shadows
     * and uneven desk lamps while keeping printed ink dark, crisp, and color-true.
     */
    private fun applyBookShadowAndGutterClean(pixels: IntArray, w: Int, h: Int) {
        val n = w * h
        val lum = IntArray(n)
        for (i in 0 until n) {
            val c = pixels[i]
            lum[i] = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
        }

        // 2D summed-area table for local illumination envelope
        val integral = LongArray((w + 1) * (h + 1))
        val stride = w + 1
        for (y in 1..h) {
            var rowSum = 0L
            val srcRow = (y - 1) * w
            val dstRow = y * stride
            val prevRow = (y - 1) * stride
            for (x in 1..w) {
                rowSum += lum[srcRow + (x - 1)]
                integral[dstRow + x] = integral[prevRow + x] + rowSum
            }
        }

        // Larger radius flattens broad book-spine & hand shadows without haloing around text
        val radius = max(20, min(w, h) / 12)
        val correctedLum = IntArray(n)
        for (y in 0 until h) {
            val y1 = max(0, y - radius)
            val y2 = min(h - 1, y + radius)
            val r1 = y1 * stride
            val r2 = (y2 + 1) * stride
            val row = y * w
            for (x in 0 until w) {
                val x1 = max(0, x - radius)
                val x2 = min(w - 1, x + radius)
                val count = (x2 - x1 + 1) * (y2 - y1 + 1)
                val localBg = max(
                    42f,
                    (integral[r2 + x2 + 1] - integral[r1 + x2 + 1] - integral[r2 + x1] + integral[r1 + x1]).toFloat() / count
                )
                // Lift dark spine/hand shadows cleanly toward crisp white paper (246)
                val gain = (246f / localBg).coerceIn(0.90f, 2.25f)
                val c = pixels[row + x]
                var r = (((c shr 16) and 0xFF) * gain).toInt().coerceIn(0, 255)
                var g = (((c shr 8) and 0xFF) * gain).toInt().coerceIn(0, 255)
                var b = ((c and 0xFF) * gain).toInt().coerceIn(0, 255)

                // Soft paper-white snap: cleans residual beige/grey paper grain while preserving ink
                val newY = (r * 77 + g * 150 + b * 29) shr 8
                if (newY > 224) {
                    val t = ((newY - 224) / 31f).coerceIn(0f, 1f) * 0.72f
                    r = (r + ((255 - r) * t)).toInt().coerceIn(0, 255)
                    g = (g + ((255 - g) * t)).toInt().coerceIn(0, 255)
                    b = (b + ((255 - b) * t)).toInt().coerceIn(0, 255)
                } else if (newY < 135) {
                    // Gently deepen printed text contrast without crushing diagrams
                    val darken = 0.88f
                    r = (r * darken).toInt().coerceIn(0, 255)
                    g = (g * darken).toInt().coerceIn(0, 255)
                    b = (b * darken).toInt().coerceIn(0, 255)
                }

                pixels[row + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                correctedLum[row + x] = (r * 77 + g * 150 + b * 29) shr 8
            }
        }

        // Mild 3x3 luminance unsharp mask (0.28) to optimize printed text clarity
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val center = correctedLum[row + x]
                val blur = (
                    correctedLum[row - w + x] + correctedLum[row + w + x] +
                        correctedLum[row + x - 1] + correctedLum[row + x + 1] + (center * 4)
                    ) shr 3
                val delta = ((center - blur) * 0.28f).toInt()
                if (delta != 0) {
                    val c = pixels[row + x]
                    val r = (((c shr 16) and 0xFF) + delta).coerceIn(0, 255)
                    val g = (((c shr 8) and 0xFF) + delta).coerceIn(0, 255)
                    val b = ((c and 0xFF) + delta).coerceIn(0, 255)
                    pixels[row + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }
    }

    /**
     * Perceptual grayscale with percentile contrast stretch + mild unsharp edge crisping.
     */
    private fun applyGrayscale(pixels: IntArray, w: Int, h: Int) {
        val n = pixels.size
        val lum = IntArray(n)
        val hist = IntArray(256)
        for (i in 0 until n) {
            val c = pixels[i]
            val y = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
            lum[i] = y
            hist[y]++
        }
        val low = percentile(hist, n, 0.02f).coerceAtMost(85)
        val high = percentile(hist, n, 0.94f).coerceAtLeast(low + 40)
        val range = (high - low).toFloat()

        for (i in 0 until n) {
            lum[i] = (((lum[i] - low) * 255f) / range).toInt().coerceIn(0, 255)
        }

        // Mild 3x3 unsharp mask (amount = 0.25) to sharpen printed text without ringing
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val center = lum[row + x]
                val sharpened = if (x in 1 until w - 1 && y in 1 until h - 1) {
                    val blur = (
                        lum[row - w + x] + lum[row + w + x] +
                            lum[row + x - 1] + lum[row + x + 1] + (center * 4)
                        ) shr 3
                    (center + ((center - blur) * 0.25f)).toInt().coerceIn(0, 255)
                } else {
                    center
                }
                pixels[row + x] = (0xFF shl 24) or (sharpened shl 16) or (sharpened shl 8) or sharpened
            }
        }
    }

    /**
     * O(W*H) integral-image Bradley/Sauvola local adaptive thresholding.
     * Handles uneven desk shadows cleanly while keeping thin printed text intact.
     */
    private fun applyAdaptiveBlackAndWhite(pixels: IntArray, w: Int, h: Int) {
        val n = w * h
        val lum = IntArray(n)
        for (i in 0 until n) {
            val c = pixels[i]
            lum[i] = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
        }

        // Build 2D summed-area table (integral image)
        val integral = LongArray((w + 1) * (h + 1))
        val stride = w + 1
        for (y in 1..h) {
            var rowSum = 0L
            val srcRow = (y - 1) * w
            val dstRow = y * stride
            val prevRow = (y - 1) * stride
            for (x in 1..w) {
                rowSum += lum[srcRow + (x - 1)]
                integral[dstRow + x] = integral[prevRow + x] + rowSum
            }
        }

        val radius = max(12, min(w, h) / 28)
        for (y in 0 until h) {
            val y1 = max(0, y - radius)
            val y2 = min(h - 1, y + radius)
            val r1 = y1 * stride
            val r2 = (y2 + 1) * stride
            val row = y * w
            for (x in 0 until w) {
                val x1 = max(0, x - radius)
                val x2 = min(w - 1, x + radius)
                val count = (x2 - x1 + 1) * (y2 - y1 + 1)
                val sum = integral[r2 + x2 + 1] - integral[r1 + x2 + 1] - integral[r2 + x1] + integral[r1 + x1]
                val localMean = sum.toFloat() / count
                val v = lum[row + x]

                // Soft-transition threshold: preserves anti-aliased thin strokes instead of harsh jagged 1-bit
                val cutoff = localMean * 0.87f
                val outVal = when {
                    v >= cutoff -> 255
                    v <= cutoff * 0.65f -> 12
                    else -> (((v - cutoff * 0.65f) / max(1f, cutoff * 0.35f)) * 220f).toInt().coerceIn(12, 245)
                }
                pixels[row + x] = (0xFF shl 24) or (outVal shl 16) or (outVal shl 8) or outVal
            }
        }
    }

    /**
     * Illumination normalization for handwritten notes, faint pencil, and colored ink.
     * Divides out slow lighting gradients via a large-window integral box mean without thresholding out strokes.
     */
    private fun applyNotesIlluminationFix(pixels: IntArray, w: Int, h: Int) {
        val n = w * h
        val lum = IntArray(n)
        for (i in 0 until n) {
            val c = pixels[i]
            lum[i] = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
        }

        val integral = LongArray((w + 1) * (h + 1))
        val stride = w + 1
        for (y in 1..h) {
            var rowSum = 0L
            val srcRow = (y - 1) * w
            val dstRow = y * stride
            val prevRow = (y - 1) * stride
            for (x in 1..w) {
                rowSum += lum[srcRow + (x - 1)]
                integral[dstRow + x] = integral[prevRow + x] + rowSum
            }
        }

        val radius = max(24, min(w, h) / 14)
        for (y in 0 until h) {
            val y1 = max(0, y - radius)
            val y2 = min(h - 1, y + radius)
            val r1 = y1 * stride
            val r2 = (y2 + 1) * stride
            val row = y * w
            for (x in 0 until w) {
                val x1 = max(0, x - radius)
                val x2 = min(w - 1, x + radius)
                val count = (x2 - x1 + 1) * (y2 - y1 + 1)
                val localBg = max(48f, (integral[r2 + x2 + 1] - integral[r1 + x2 + 1] - integral[r2 + x1] + integral[r1 + x1]).toFloat() / count)
                // Gentle gain capped at 1.65 so faint pencil stays visible and noise isn't blown up
                val gain = (238f / localBg).coerceIn(0.85f, 1.65f)
                val c = pixels[row + x]
                val r = (((c shr 16) and 0xFF) * gain).toInt().coerceIn(0, 255)
                val g = (((c shr 8) and 0xFF) * gain).toInt().coerceIn(0, 255)
                val b = ((c and 0xFF) * gain).toInt().coerceIn(0, 255)
                pixels[row + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    private fun percentile(hist: IntArray, total: Int, fraction: Float): Int {
        val target = (total * fraction).toInt()
        var acc = 0
        for (v in 0..255) {
            acc += hist[v]
            if (acc >= target) return v
        }
        return 255
    }
}
