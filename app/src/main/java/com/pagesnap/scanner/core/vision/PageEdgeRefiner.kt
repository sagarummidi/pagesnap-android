package com.pagesnap.scanner.core.vision

import android.graphics.Bitmap
import com.pagesnap.scanner.core.data.model.ScanMode
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * High-precision conventional CV page cropper & line-intersection corner refiner (zero AI).
 *
 * 1. Post-capture RGB + Chroma + Multi-Channel Sobel detection at ~440px directly on the actual
 *    EXIF-upright captured/imported photo (eliminates shutter-lag & preview/capture FOV drift).
 * 2. Robust 4-Edge Trimmed Line Fitting + Line Intersection: samples 24 normal profiles along
 *    each side (skipping corner tips so rounded corners or fingers don't corrupt the crop),
 *    fits 4 straight lines via MAD-trimmed least squares, and intersects them for razor-sharp corners.
 */
object PageEdgeRefiner {

    private data class Line2D(val a: Float, val b: Float, val c: Float)

    /**
     * Runs high-resolution RGB+Chroma page detection and line-intersection refinement directly on
     * an EXIF-upright [Bitmap]. Always deterministic and offline.
     */
    fun detectAndRefineOnBitmap(
        bitmap: Bitmap,
        isSpread: Boolean = false,
        priorQuad: PageQuad? = null,
        maxLongSide: Int = 440
    ): PageQuad? {
        val srcW = bitmap.width
        val srcH = bitmap.height
        if (srcW < 32 || srcH < 32) return priorQuad

        val scale = min(1f, maxLongSide.toFloat() / max(srcW, srcH).toFloat())
        val w = max(32, (srcW * scale).roundToInt())
        val h = max(32, (srcH * scale).roundToInt())
        val scaled = if (w == srcW && h == srcH) bitmap else Bitmap.createScaledBitmap(bitmap, w, h, true)

        try {
            val n = w * h
            val pixels = IntArray(n)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)

            val rArr = IntArray(n)
            val gArr = IntArray(n)
            val bArr = IntArray(n)
            val lumaBytes = ByteArray(n)
            val paperBytes = ByteArray(n)

            for (i in 0 until n) {
                val c = pixels[i]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                rArr[i] = r
                gArr[i] = g
                bArr[i] = b
                val lum = (77 * r + 150 * g + 29 * b) shr 8
                val maxCh = max(r, max(g, b))
                val minCh = min(r, min(g, b))
                val chroma = maxCh - minCh
                // White/cream paper has high luma & low chroma; warm wood/colored desks have higher chroma
                val paperScore = (lum - (chroma * 0.60f).toInt()).coerceIn(0, 255)
                lumaBytes[i] = lum.toByte()
                paperBytes[i] = paperScore.toByte()
            }

            // Compute multi-channel RGB Sobel gradient magnitude (catches isoluminant color edges too)
            val rgbGrad = computeRgbSobelGradient(rArr, gArr, bArr, w, h)
            val smoothPaper = IntArray(n)
            applyBox3x3(paperBytes, smoothPaper, w, h)

            val mode = if (isSpread) ScanMode.DOUBLE_PAGE_BOOK else ScanMode.SINGLE_PAGE
            val detector = YPlanePageDetector()

            val detPaper = detector.detect(YFrame(w, h, paperBytes), mode, priorQuad)
            val detLuma = detector.detect(YFrame(w, h, lumaBytes), mode, priorQuad)

            var bestQuad: PageQuad? = null
            var bestScore = 0f

            if (detPaper.quad != null && detPaper.candidateScore >= bestScore) {
                bestQuad = detPaper.quad
                bestScore = detPaper.candidateScore
            }
            if (detLuma.quad != null && detLuma.candidateScore > bestScore + 0.03f) {
                bestQuad = detLuma.quad
                bestScore = detLuma.candidateScore
            }

            // If we have a valid candidate, snap all 4 edges via robust line-fitting + intersection on the RGB gradient map
            val baseQuad = bestQuad ?: priorQuad ?: return null
            val refined = refineQuadByLineIntersection(
                quad = baseQuad,
                grad = rgbGrad,
                smooth = smoothPaper,
                w = w,
                h = h
            )
            return if (refined.isConvex() && refined.areaRatio() >= 0.08f) refined else baseQuad
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    /**
     * Refines a rough 4-corner quadrilateral by fitting a robust straight line to each of the 4 sides
     * using normal-profile edge detection (skipping corner tips) and intersecting the 4 lines.
     */
    fun refineQuadByLineIntersection(
        quad: PageQuad,
        grad: IntArray,
        smooth: IntArray,
        w: Int,
        h: Int
    ): PageQuad {
        if (w < 24 || h < 24 || !quad.isConvex()) return quad

        val pts = quad.points().map { NormPoint(it.x * (w - 1), it.y * (h - 1)) }
        val cx = (pts[0].x + pts[1].x + pts[2].x + pts[3].x) * 0.25f
        val cy = (pts[0].y + pts[1].y + pts[2].y + pts[3].y) * 0.25f

        val searchRadius = (min(w, h) * 0.055f).roundToInt().coerceIn(4, 22)
        val lines = Array(4) { e ->
            fitEdgeLine(
                a = pts[e],
                b = pts[(e + 1) % 4],
                cx = cx,
                cy = cy,
                grad = grad,
                smooth = smooth,
                w = w,
                h = h,
                searchRadius = searchRadius
            )
        }

        // Top = lines[0], Right = lines[1], Bottom = lines[2], Left = lines[3]
        val tl = intersect(lines[0], lines[3]) ?: pts[0]
        val tr = intersect(lines[0], lines[1]) ?: pts[1]
        val br = intersect(lines[2], lines[1]) ?: pts[2]
        val bl = intersect(lines[2], lines[3]) ?: pts[3]

        val candidate = PageQuad(
            topLeft = NormPoint((tl.x / (w - 1)).coerceIn(0f, 1f), (tl.y / (h - 1)).coerceIn(0f, 1f)),
            topRight = NormPoint((tr.x / (w - 1)).coerceIn(0f, 1f), (tr.y / (h - 1)).coerceIn(0f, 1f)),
            bottomRight = NormPoint((br.x / (w - 1)).coerceIn(0f, 1f), (br.y / (h - 1)).coerceIn(0f, 1f)),
            bottomLeft = NormPoint((bl.x / (w - 1)).coerceIn(0f, 1f), (bl.y / (h - 1)).coerceIn(0f, 1f))
        )

        if (!candidate.isConvex()) return quad
        if (candidate.areaRatio() < 0.08f) return quad
        if (candidate.averageCornerDelta(quad) > 0.11f) return quad
        return candidate
    }

    private fun fitEdgeLine(
        a: NormPoint,
        b: NormPoint,
        cx: Float,
        cy: Float,
        grad: IntArray,
        smooth: IntArray,
        w: Int,
        h: Int,
        searchRadius: Int
    ): Line2D {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len = hypot(dx, dy)
        if (len < 12f) return lineFromPoints(a, b)

        // Unit tangent along edge
        val tx = dx / len
        val ty = dy / len

        // Outward unit normal pointing away from quad centroid
        var nx = -ty
        var ny = tx
        val midX = (a.x + b.x) * 0.5f
        val midY = (a.y + b.y) * 0.5f
        if (nx * (midX - cx) + ny * (midY - cy) < 0f) {
            nx = -nx
            ny = -ny
        }

        val numSamples = 24
        val sampleT = FloatArray(numSamples)
        val sampleS = FloatArray(numSamples)
        var count = 0

        for (i in 0 until numSamples) {
            // Skip outer 14% near corners so fingers, shadows, or rounded corners don't skew the line
            val t = 0.14f + 0.72f * (i.toFloat() / (numSamples - 1))
            val baseX = a.x + dx * t
            val baseY = a.y + dy * t

            var bestS = 0f
            var bestScore = 0f

            for (s in -searchRadius..searchRadius) {
                val px = (baseX + nx * s).roundToInt()
                val py = (baseY + ny * s).roundToInt()
                if (px < 2 || px >= w - 2 || py < 2 || py >= h - 2) continue

                val g = grad[py * w + px].toFloat()
                if (g < 10f) continue

                // Outward contrast bonus: paper (inward, s-2) is usually brighter than desk (outward, s+2)
                val inX = (baseX + nx * (s - 2)).roundToInt().coerceIn(0, w - 1)
                val inY = (baseY + ny * (s - 2)).roundToInt().coerceIn(0, h - 1)
                val outX = (baseX + nx * (s + 2)).roundToInt().coerceIn(0, w - 1)
                val outY = (baseY + ny * (s + 2)).roundToInt().coerceIn(0, h - 1)
                val contrast = (smooth[inY * w + inX] - smooth[outY * w + outX]).coerceAtLeast(0).toFloat()

                // Slight preference for boundaries near the initial contour so interior text doesn't hijack the edge
                val distWeight = 1f - 0.18f * (abs(s).toFloat() / searchRadius.coerceAtLeast(1))
                val score = (g + contrast * 0.45f) * distWeight
                if (score > bestScore) {
                    bestScore = score
                    bestS = s.toFloat()
                }
            }

            if (bestScore >= 18f) {
                sampleT[count] = t - 0.5f
                sampleS[count] = bestS
                count++
            }
        }

        if (count < 6) return lineFromPoints(a, b)

        // Robust outlier rejection via median + MAD on normal offsets
        val sortedS = sampleS.copyOf(count).also { it.sort() }
        val medianS = sortedS[count / 2]
        val absDevs = FloatArray(count) { abs(sampleS[it] - medianS) }.also { it.sort() }
        val mad = absDevs[count / 2]
        val inlierTol = max(2.2f, mad * 2.5f)

        // Fit s(u) = intercept + slope * u where u = t - 0.5f using inliers
        var sumU = 0.0
        var sumS = 0.0
        var sumUU = 0.0
        var sumUS = 0.0
        var inliers = 0
        for (i in 0 until count) {
            if (abs(sampleS[i] - medianS) <= inlierTol) {
                val u = sampleT[i].toDouble()
                val s = sampleS[i].toDouble()
                sumU += u
                sumS += s
                sumUU += u * u
                sumUS += u * s
                inliers++
            }
        }

        if (inliers < 4) return lineFromPoints(a, b)

        val denom = inliers * sumUU - sumU * sumU
        val slope = if (abs(denom) > 1e-6) ((inliers * sumUS - sumU * sumS) / denom).toFloat() else 0f
        val intercept = ((sumS - slope * sumU) / inliers).toFloat()

        // Clamp slope so noisy samples can't tilt an edge excessively
        val clampedSlope = slope.coerceIn(-len * 0.15f, len * 0.15f)
        val sStart = intercept + clampedSlope * (-0.5f)
        val sEnd = intercept + clampedSlope * (0.5f)

        val p1 = NormPoint(a.x + nx * sStart, a.y + ny * sStart)
        val p2 = NormPoint(b.x + nx * sEnd, b.y + ny * sEnd)
        return lineFromPoints(p1, p2)
    }

    private fun lineFromPoints(p1: NormPoint, p2: NormPoint): Line2D {
        val a = p1.y - p2.y
        val b = p2.x - p1.x
        val c = p1.x * p2.y - p2.x * p1.y
        return Line2D(a, b, c)
    }

    private fun intersect(l1: Line2D, l2: Line2D): NormPoint? {
        val det = l1.a * l2.b - l2.a * l1.b
        if (abs(det) < 1e-5f) return null
        val x = (l1.b * l2.c - l2.b * l1.c) / det
        val y = (l2.a * l1.c - l1.a * l2.c) / det
        if (!x.isFinite() || !y.isFinite()) return null
        return NormPoint(x, y)
    }

    private fun computeRgbSobelGradient(
        r: IntArray,
        g: IntArray,
        b: IntArray,
        w: Int,
        h: Int
    ): IntArray {
        val out = IntArray(w * h)
        for (y in 1 until h - 1) {
            val row = y * w
            val up = row - w
            val dn = row + w
            for (x in 1 until w - 1) {
                val mr = sobelAt(r, up, row, dn, x)
                val mg = sobelAt(g, up, row, dn, x)
                val mb = sobelAt(b, up, row, dn, x)
                out[row + x] = max(mr, max(mg, mb)).coerceIn(0, 255)
            }
        }
        return out
    }

    private fun sobelAt(ch: IntArray, up: Int, row: Int, dn: Int, x: Int): Int {
        val gx = -ch[up + x - 1] + ch[up + x + 1] -
            2 * ch[row + x - 1] + 2 * ch[row + x + 1] -
            ch[dn + x - 1] + ch[dn + x + 1]
        val gy = -ch[up + x - 1] - 2 * ch[up + x] - ch[up + x + 1] +
            ch[dn + x - 1] + 2 * ch[dn + x] + ch[dn + x + 1]
        return (abs(gx) + abs(gy)) shr 2
    }

    private fun applyBox3x3(src: ByteArray, dst: IntArray, w: Int, h: Int) {
        for (y in 0 until h) {
            val row = y * w
            val yUp = max(0, y - 1) * w
            val yDn = min(h - 1, y + 1) * w
            for (x in 0 until w) {
                val xL = max(0, x - 1)
                val xR = min(w - 1, x + 1)
                val sum = (src[yUp + xL].toInt() and 0xFF) +
                    2 * (src[yUp + x].toInt() and 0xFF) +
                    (src[yUp + xR].toInt() and 0xFF) +
                    2 * (src[row + xL].toInt() and 0xFF) +
                    4 * (src[row + x].toInt() and 0xFF) +
                    2 * (src[row + xR].toInt() and 0xFF) +
                    (src[yDn + xL].toInt() and 0xFF) +
                    2 * (src[yDn + x].toInt() and 0xFF) +
                    (src[yDn + xR].toInt() and 0xFF)
                dst[row + x] = sum shr 4
            }
        }
    }
}
