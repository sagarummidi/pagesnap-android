package com.pagesnap.scanner.core.vision

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Deterministic 2D projective homography perspective warper (conventional CV, zero AI).
 * Maps a detected 4-point quadrilateral back to an upright orthographic rectangle
 * with bilinear interpolation and conservative crop margin.
 */
object PerspectiveWarper {

    fun warp(
        source: Bitmap,
        normalizedQuad: PageQuad,
        conservativeMargin: Float = 0.025f,
        maxLongSide: Int = 2048
    ): Bitmap {
        val sw = source.width
        val sh = source.height
        val expanded = normalizedQuad.expandedWithMargin(conservativeMargin)

        val sx0 = expanded.topLeft.x * (sw - 1)
        val sy0 = expanded.topLeft.y * (sh - 1)
        val sx1 = expanded.topRight.x * (sw - 1)
        val sy1 = expanded.topRight.y * (sh - 1)
        val sx2 = expanded.bottomRight.x * (sw - 1)
        val sy2 = expanded.bottomRight.y * (sh - 1)
        val sx3 = expanded.bottomLeft.x * (sw - 1)
        val sy3 = expanded.bottomLeft.y * (sh - 1)

        val topW = hypot(sx1 - sx0, sy1 - sy0)
        val botW = hypot(sx2 - sx3, sy2 - sy3)
        val leftH = hypot(sx3 - sx0, sy3 - sy0)
        val rightH = hypot(sx2 - sx1, sy2 - sy1)

        var outW = max(64, ((topW + botW) * 0.5f).roundToInt())
        var outH = max(64, ((leftH + rightH) * 0.5f).roundToInt())

        val scale = min(1f, maxLongSide.toFloat() / max(outW, outH).toFloat())
        outW = max(64, (outW * scale).roundToInt())
        outH = max(64, (outH * scale).roundToInt())

        val h = computeInverseHomography(
            dstW = outW,
            dstH = outH,
            srcX = floatArrayOf(sx0, sx1, sx2, sx3),
            srcY = floatArrayOf(sy0, sy1, sy2, sy3)
        ) ?: return Bitmap.createScaledBitmap(source, outW, outH, true)

        val srcPixels = IntArray(sw * sh)
        source.getPixels(srcPixels, 0, sw, 0, 0, sw, sh)
        val dstPixels = IntArray(outW * outH)

        val h0 = h[0]; val h1 = h[1]; val h2 = h[2]
        val h3 = h[3]; val h4 = h[4]; val h5 = h[5]
        val h6 = h[6]; val h7 = h[7]

        val maxX = sw - 2
        val maxY = sh - 2

        for (v in 0 until outH) {
            val rowBase = v * outW
            val v1 = h1 * v + h2
            val v4 = h4 * v + h5
            val v7 = h7 * v + 1.0
            for (u in 0 until outW) {
                val denom = h6 * u + v7
                val sx = ((h0 * u + v1) / denom).toFloat()
                val sy = ((h3 * u + v4) / denom).toFloat()

                if (sx >= 0f && sx < maxX && sy >= 0f && sy < maxY) {
                    val x0 = sx.toInt()
                    val y0 = sy.toInt()
                    val fx = sx - x0
                    val fy = sy - y0
                    val idx00 = y0 * sw + x0
                    val c00 = srcPixels[idx00]
                    val c10 = srcPixels[idx00 + 1]
                    val c01 = srcPixels[idx00 + sw]
                    val c11 = srcPixels[idx00 + sw + 1]

                    val w00 = (1f - fx) * (1f - fy)
                    val w10 = fx * (1f - fy)
                    val w01 = (1f - fx) * fy
                    val w11 = fx * fy

                    val r = (((c00 shr 16) and 0xFF) * w00 + ((c10 shr 16) and 0xFF) * w10 +
                        ((c01 shr 16) and 0xFF) * w01 + ((c11 shr 16) and 0xFF) * w11).toInt().coerceIn(0, 255)
                    val g = (((c00 shr 8) and 0xFF) * w00 + ((c10 shr 8) and 0xFF) * w10 +
                        ((c01 shr 8) and 0xFF) * w01 + ((c11 shr 8) and 0xFF) * w11).toInt().coerceIn(0, 255)
                    val b = ((c00 and 0xFF) * w00 + (c10 and 0xFF) * w10 +
                        (c01 and 0xFF) * w01 + (c11 and 0xFF) * w11).toInt().coerceIn(0, 255)

                    dstPixels[rowBase + u] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                } else {
                    val cx = sx.roundToInt().coerceIn(0, sw - 1)
                    val cy = sy.roundToInt().coerceIn(0, sh - 1)
                    dstPixels[rowBase + u] = srcPixels[cy * sw + cx]
                }
            }
        }

        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        out.setPixels(dstPixels, 0, outW, 0, 0, outW, outH)
        return out
    }

    internal fun computeInverseHomography(
        dstW: Int,
        dstH: Int,
        srcX: FloatArray,
        srcY: FloatArray
    ): DoubleArray? {
        val dstX = doubleArrayOf(0.0, (dstW - 1).toDouble(), (dstW - 1).toDouble(), 0.0)
        val dstY = doubleArrayOf(0.0, 0.0, (dstH - 1).toDouble(), (dstH - 1).toDouble())

        val m = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val u = dstX[i]
            val v = dstY[i]
            val x = srcX[i].toDouble()
            val y = srcY[i].toDouble()

            val r1 = i * 2
            m[r1][0] = u; m[r1][1] = v; m[r1][2] = 1.0
            m[r1][3] = 0.0; m[r1][4] = 0.0; m[r1][5] = 0.0
            m[r1][6] = -x * u; m[r1][7] = -x * v; m[r1][8] = x

            val r2 = r1 + 1
            m[r2][0] = 0.0; m[r2][1] = 0.0; m[r2][2] = 0.0
            m[r2][3] = u; m[r2][4] = v; m[r2][5] = 1.0
            m[r2][6] = -y * u; m[r2][7] = -y * v; m[r2][8] = y
        }

        for (col in 0 until 8) {
            var pivot = col
            for (r in col + 1 until 8) {
                if (abs(m[r][col]) > abs(m[pivot][col])) pivot = r
            }
            val tmp = m[col]; m[col] = m[pivot]; m[pivot] = tmp
            val diag = m[col][col]
            if (abs(diag) < 1e-10) return null
            for (j in col..8) m[col][j] /= diag
            for (r in 0 until 8) {
                if (r == col) continue
                val factor = m[r][col]
                for (j in col..8) m[r][j] -= factor * m[col][j]
            }
        }
        return DoubleArray(8) { m[it][8] }
    }
}
