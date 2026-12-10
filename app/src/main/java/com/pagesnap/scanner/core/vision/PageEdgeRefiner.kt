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
 * Uses a 3-Cue strategy directly on the EXIF-upright captured/imported photo at ~440px:
 *   - Cue A/B: Dual-Cue Edge-Enclosed + Biased Otsu on both Paper-Chroma and Luma maps.
 *   - Cue C: Center-Seeded RGB Paper Region Grower (stops at RGB Sobel barriers & chroma jumps,
 *            immune to bright lamps/curtains at the outer edges of the photo).
 * All candidates are scored by RGB border gradient & convexity, then refined via
 * Robust 4-Edge Trimmed Line Fitting + Line Intersection for razor-sharp corners.
 */
object PageEdgeRefiner {

    private data class Line2D(val a: Float, val b: Float, val c: Float)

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

            val rgbGrad = computeRgbSobelGradient(rArr, gArr, bArr, w, h)
            val smoothPaper = IntArray(n)
            applyBox3x3(paperBytes, smoothPaper, w, h)

            val mode = if (isSpread) ScanMode.DOUBLE_PAGE_BOOK else ScanMode.SINGLE_PAGE
            val detector = YPlanePageDetector()

            val candidates = mutableListOf<PageQuad>()
            detector.detect(YFrame(w, h, paperBytes), mode, priorQuad).quad?.let { candidates += it }
            detector.detect(YFrame(w, h, lumaBytes), mode, priorQuad).quad?.let { candidates += it }
            detectCenterSeededPaperQuad(rArr, gArr, bArr, rgbGrad, w, h, mode)?.let { candidates += it }
            if (priorQuad != null && priorQuad.isConvex()) candidates += priorQuad

            if (candidates.isEmpty()) return null

            // Refine each candidate with 4-edge line intersection and score on the RGB gradient map
            var bestQuad: PageQuad? = null
            var bestScore = -1f
            for (cand in candidates) {
                val refined = refineQuadByLineIntersection(cand, rgbGrad, smoothPaper, w, h)
                if (!refined.isConvex()) continue
                val area = refined.areaRatio()
                if (area < 0.10f || area > 0.96f) continue
                val edgeScore = measureRgbBorderScore(rgbGrad, smoothPaper, w, h, refined)
                val areaScore = (1f - abs(area - 0.52f) / 0.58f).coerceIn(0.25f, 1f)
                val score = edgeScore * 0.68f + areaScore * 0.32f
                if (score > bestScore) {
                    bestScore = score
                    bestQuad = refined
                }
            }

            return bestQuad ?: candidates.first()
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    /**
     * Cue C: Center-Seeded RGB Paper Region Grower.
     * Samples the bright paper color inside the central 24% of the frame (ignoring dark printed ink),
     * then grows outward while blocked by strong RGB Sobel edges and color jumps.
     */
    private fun detectCenterSeededPaperQuad(
        rArr: IntArray,
        gArr: IntArray,
        bArr: IntArray,
        rgbGrad: IntArray,
        w: Int,
        h: Int,
        mode: ScanMode
    ): PageQuad? {
        val x0 = (w * 0.38f).toInt()
        val x1 = (w * 0.62f).toInt()
        val y0 = (h * 0.38f).toInt()
        val y1 = (h * 0.62f).toInt()
        val rSamples = mutableListOf<Int>()
        val gSamples = mutableListOf<Int>()
        val bSamples = mutableListOf<Int>()
        for (y in y0..y1 step 2) {
            val row = y * w
            for (x in x0..x1 step 2) {
                val idx = row + x
                val lum = (77 * rArr[idx] + 150 * gArr[idx] + 29 * bArr[idx]) shr 8
                if (lum >= 100) {
                    rSamples += rArr[idx]
                    gSamples += gArr[idx]
                    bSamples += bArr[idx]
                }
            }
        }
        if (rSamples.size < 12) return null
        rSamples.sort(); gSamples.sort(); bSamples.sort()
        val p70 = (rSamples.size * 0.70f).toInt().coerceIn(0, rSamples.lastIndex)
        val refR = rSamples[p70]
        val refG = gSamples[p70]
        val refB = bSamples[p70]

        val n = w * h
        val visited = ByteArray(n)
        val queue = IntArray(n)
        var head = 0
        var tail = 0

        val colorTol = 46
        val gradBarrier = 24

        fun matchesPaper(idx: Int): Boolean {
            if (rgbGrad[idx] >= gradBarrier) return false
            val dr = abs(rArr[idx] - refR)
            val dg = abs(gArr[idx] - refG)
            val db = abs(bArr[idx] - refB)
            return max(dr, max(dg, db)) <= colorTol
        }

        for (y in y0..y1) {
            val row = y * w
            for (x in x0..x1) {
                val idx = row + x
                if (visited[idx].toInt() == 0 && matchesPaper(idx)) {
                    visited[idx] = 1
                    queue[tail++] = idx
                }
            }
        }
        if (tail < 20) return null

        var minSum = Int.MAX_VALUE; var maxSum = Int.MIN_VALUE
        var minDiff = Int.MAX_VALUE; var maxDiff = Int.MIN_VALUE
        var tlX = x0; var tlY = y0
        var trX = x1; var trY = y0
        var brX = x1; var brY = y1
        var blX = x0; var blY = y1
        var minX = w; var maxX = 0; var minY = h; var maxY = 0

        while (head < tail) {
            val cur = queue[head++]
            val cx = cur % w
            val cy = cur / w
            if (cx < minX) minX = cx
            if (cx > maxX) maxX = cx
            if (cy < minY) minY = cy
            if (cy > maxY) maxY = cy

            val s = cx + cy
            val d = cx - cy
            if (s < minSum) { minSum = s; tlX = cx; tlY = cy }
            if (s > maxSum) { maxSum = s; brX = cx; brY = cy }
            if (d > maxDiff) { maxDiff = d; trX = cx; trY = cy }
            if (d < minDiff) { minDiff = d; blX = cx; blY = cy }

            if (cx > 1) {
                val l = cur - 1
                if (visited[l].toInt() == 0 && matchesPaper(l)) { visited[l] = 1; queue[tail++] = l }
            }
            if (cx < w - 2) {
                val r = cur + 1
                if (visited[r].toInt() == 0 && matchesPaper(r)) { visited[r] = 1; queue[tail++] = r }
            }
            if (cy > 1) {
                val u = cur - w
                if (visited[u].toInt() == 0 && matchesPaper(u)) { visited[u] = 1; queue[tail++] = u }
            }
            if (cy < h - 2) {
                val dn = cur + w
                if (visited[dn].toInt() == 0 && matchesPaper(dn)) { visited[dn] = 1; queue[tail++] = dn }
            }
        }

        // Reject if region bled across 3+ image borders
        var borders = 0
        if (minX <= 2) borders++
        if (maxX >= w - 3) borders++
        if (minY <= 2) borders++
        if (maxY >= h - 3) borders++
        if (borders >= 3) return null

        val quad = PageQuad(
            topLeft = NormPoint(tlX.toFloat() / (w - 1), tlY.toFloat() / (h - 1)),
            topRight = NormPoint(trX.toFloat() / (w - 1), trY.toFloat() / (h - 1)),
            bottomRight = NormPoint(brX.toFloat() / (w - 1), brY.toFloat() / (h - 1)),
            bottomLeft = NormPoint(blX.toFloat() / (w - 1), blY.toFloat() / (h - 1))
        )
        if (!quad.isConvex()) return null
        val qArea = quad.areaRatio()
        if (qArea < 0.12f || qArea > 0.93f) return null
        val aspect = quad.aspectRatio(w.toFloat() / h.toFloat())
        val aspectOk = if (mode == ScanMode.DOUBLE_PAGE_BOOK) aspect in 0.75f..2.7f else aspect in 0.42f..1.95f
        return if (aspectOk) quad else null
    }

    private fun measureRgbBorderScore(
        rgbGrad: IntArray,
        smoothPaper: IntArray,
        w: Int,
        h: Int,
        quad: PageQuad
    ): Float {
        val pts = quad.points()
        val c = quad.center()
        var scoreSum = 0f
        var total = 0
        for (e in 0 until 4) {
            val a = pts[e]
            val b = pts[(e + 1) % 4]
            val dx = (b.x - a.x) * (w - 1)
            val dy = (b.y - a.y) * (h - 1)
            val len = hypot(dx, dy).coerceAtLeast(1f)
            var nx = -dy / len
            var ny = dx / len
            val mx = ((a.x + b.x) * 0.5f - c.x) * (w - 1)
            val my = ((a.y + b.y) * 0.5f - c.y) * (h - 1)
            if (nx * mx + ny * my < 0f) { nx = -nx; ny = -ny }

            for (s in 1..10) {
                val t = 0.12f + 0.76f * (s / 11f)
                val px = ((a.x + (b.x - a.x) * t) * (w - 1)).roundToInt().coerceIn(2, w - 3)
                val py = ((a.y + (b.y - a.y) * t) * (h - 1)).roundToInt().coerceIn(2, h - 3)
                var localMax = 0
                for (oy in -1..1) {
                    val row = (py + oy) * w
                    for (ox in -1..1) {
                        val g = rgbGrad[row + px + ox]
                        if (g > localMax) localMax = g
                    }
                }
                val inX = (px - nx * 3f).roundToInt().coerceIn(0, w - 1)
                val inY = (py - ny * 3f).roundToInt().coerceIn(0, h - 1)
                val outX = (px + nx * 3f).roundToInt().coerceIn(0, w - 1)
                val outY = (py + ny * 3f).roundToInt().coerceIn(0, h - 1)
                val outwardDrop = (smoothPaper[inY * w + inX] - smoothPaper[outY * w + outX]).coerceAtLeast(0)
                val hit = if (localMax >= 16 || outwardDrop >= 18) 1f else 0f
                scoreSum += hit
                total++
            }
        }
        return if (total == 0) 0f else scoreSum / total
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

        val tx = dx / len
        val ty = dy / len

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

                val inX = (baseX + nx * (s - 2)).roundToInt().coerceIn(0, w - 1)
                val inY = (baseY + ny * (s - 2)).roundToInt().coerceIn(0, h - 1)
                val outX = (baseX + nx * (s + 2)).roundToInt().coerceIn(0, w - 1)
                val outY = (baseY + ny * (s + 2)).roundToInt().coerceIn(0, h - 1)
                val contrast = (smooth[inY * w + inX] - smooth[outY * w + outX]).coerceAtLeast(0).toFloat()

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

        val sortedS = sampleS.copyOf(count).also { it.sort() }
        val medianS = sortedS[count / 2]
        val absDevs = FloatArray(count) { abs(sampleS[it] - medianS) }.also { it.sort() }
        val mad = absDevs[count / 2]
        val inlierTol = max(2.2f, mad * 2.5f)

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
