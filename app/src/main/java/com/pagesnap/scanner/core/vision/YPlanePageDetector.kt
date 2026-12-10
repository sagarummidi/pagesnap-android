package com.pagesnap.scanner.core.vision

import com.pagesnap.scanner.core.data.model.ScanMode
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Upright, downscaled grayscale (Y-plane) frame ready for fast conventional CV analysis.
 */
class YFrame(
    val width: Int,
    val height: Int,
    val luma: ByteArray
)

interface PageDetector {
    fun detect(
        frame: YFrame,
        mode: ScanMode,
        previousQuad: PageQuad? = null
    ): PageDetectionResult
}

/**
 * High-precision conventional CV page detector (zero AI) using a Dual-Cue strategy:
 *   1. Edge-Enclosed Foreground (Sobel gradient barrier + border flood-fill) — detects pages
 *      even on light/patterned desks and prevents bright background patches from bleeding to the border.
 *   2. Adaptive Bright-Paper Segmentation (biased Otsu + 3x3 smoothing + border isolation) — handles
 *      classic dark-desk / warm-wood scenes with clean high-contrast silhouettes.
 * Both cues produce candidate quadrilaterals refined via boundary convex-hull / extremal corners
 * and scored by area, convexity, rectangular fill, border gradient alignment, and temporal continuity.
 */
class YPlanePageDetector : PageDetector {

    private var bufSize = 0
    private var smooth = IntArray(0)
    private var grad = IntArray(0)
    private var edgeMask = ByteArray(0)
    private var bgReach = ByteArray(0)
    private var mask = ByteArray(0)
    private var visited = ByteArray(0)
    private var queue = IntArray(0)
    private val hist = IntArray(256)
    private val gradHist = IntArray(256)

    private fun ensureBuffers(n: Int) {
        if (bufSize < n) {
            bufSize = n
            smooth = IntArray(n)
            grad = IntArray(n)
            edgeMask = ByteArray(n)
            bgReach = ByteArray(n)
            mask = ByteArray(n)
            visited = ByteArray(n)
            queue = IntArray(n)
        }
    }

    override fun detect(
        frame: YFrame,
        mode: ScanMode,
        previousQuad: PageQuad?
    ): PageDetectionResult {
        val startNs = System.nanoTime()
        val w = frame.width
        val h = frame.height
        val luma = frame.luma
        val n = w * h

        if (w < 24 || h < 24 || luma.size < n) {
            return PageDetectionResult(
                quad = null,
                candidateScore = 0f,
                gutter = null,
                quality = FrameQualityMetrics(0f, 0f),
                dHash = 0L,
                analysisTimeMs = (System.nanoTime() - startNs) / 1_000_000f
            )
        }

        ensureBuffers(n)
        hist.fill(0)
        gradHist.fill(0)

        // 1. Brightness, sharpness, dHash, and 3x3 Gaussian smoothing (suppresses printed text & grain)
        var lumSum = 0L
        for (i in 0 until n) {
            val v = luma[i].toInt() and 0xFF
            hist[v]++
            lumSum += v
        }
        val meanBrightness = lumSum.toFloat() / n
        val sharpness = computeLaplacianVariance(luma, w, h)
        val dHash = PerceptualHash.computeDHash(luma, w, h)

        applyGaussian3x3(luma, smooth, w, h)

        // 2. Sobel gradient magnitude map for edge-enclosed segmentation & border scoring
        for (y in 1 until h - 1) {
            val row = y * w
            val up = row - w
            val dn = row + w
            for (x in 1 until w - 1) {
                val gx = -smooth[up + x - 1] + smooth[up + x + 1] -
                    2 * smooth[row + x - 1] + 2 * smooth[row + x + 1] -
                    smooth[dn + x - 1] + smooth[dn + x + 1]
                val gy = -smooth[up + x - 1] - 2 * smooth[up + x] - smooth[up + x + 1] +
                    smooth[dn + x - 1] + 2 * smooth[dn + x] + smooth[dn + x + 1]
                val mag = ((abs(gx) + abs(gy)) shr 2).coerceIn(0, 255)
                grad[row + x] = mag
                gradHist[mag]++
            }
        }

        val frameAspect = w.toFloat() / h.toFloat()
        var bestQuad: PageQuad? = null
        var bestScore = 0f

        // --- CUE A: Edge-Enclosed Foreground (border flood-fill blocked by strong Sobel edges) ---
        val edgeThresh = percentile(gradHist, n, 0.84f).coerceIn(14, 95)
        buildEdgeEnclosedMask(w, h, edgeThresh)
        val edgeCand = findBestQuadFromMask(w, h, frameAspect, mode, previousQuad, allowBorderTouch = false)
        if (edgeCand != null && edgeCand.second > bestScore) {
            bestQuad = edgeCand.first
            bestScore = edgeCand.second
        }

        // --- CUE B: Adaptive Bright-Paper Segmentation (slightly upward-biased Otsu so desk glints don't merge) ---
        val otsu = computeOtsuThreshold(hist, n, lumSum)
        val brightThresholds = intArrayOf(
            (otsu + 14).coerceIn(65, 228),
            otsu.coerceIn(55, 220)
        )
        for (thresh in brightThresholds) {
            for (i in 0 until n) {
                mask[i] = if (smooth[i] >= thresh) 1 else 0
            }
            // Clear 1px outer frame ring so ambient desk glare doesn't fuse with the page
            clearBorderRing(w, h, 1)
            val brightCand = findBestQuadFromMask(w, h, frameAspect, mode, previousQuad, allowBorderTouch = true)
            if (brightCand != null && brightCand.second > bestScore) {
                bestQuad = brightCand.first
                bestScore = brightCand.second
            }
        }

        // Refine best quadrilateral corners by snapping slightly toward peak Sobel edge gradient
        val refinedQuad = if (bestQuad != null && bestScore >= 0.34f) {
            refineQuadToEdges(bestQuad, w, h)
        } else {
            null
        }

        // Optional double-page spine/gutter estimation
        val gutter = if (mode == ScanMode.DOUBLE_PAGE_BOOK && refinedQuad != null) {
            estimateBookGutter(luma, w, h, refinedQuad, frameAspect)
        } else {
            null
        }

        return PageDetectionResult(
            quad = refinedQuad,
            candidateScore = if (refinedQuad != null) bestScore else 0f,
            gutter = gutter,
            quality = FrameQualityMetrics(
                meanBrightness = meanBrightness,
                sharpnessLaplacianVar = sharpness
            ),
            dHash = dHash,
            analysisTimeMs = (System.nanoTime() - startNs) / 1_000_000f
        )
    }

    private fun applyGaussian3x3(src: ByteArray, dst: IntArray, w: Int, h: Int) {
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

    /**
     * Marks strong edges (dilated by 1px to seal tiny gaps), then flood-fills background
     * from the outer image border. Everything NOT reached by background flood-fill is enclosed foreground.
     */
    private fun buildEdgeEnclosedMask(w: Int, h: Int, edgeThresh: Int) {
        val n = w * h
        edgeMask.fill(0)
        bgReach.fill(0)

        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                if (grad[row + x] >= edgeThresh) {
                    edgeMask[row + x] = 1
                    edgeMask[row + x - 1] = 1
                    edgeMask[row + x + 1] = 1
                    edgeMask[row - w + x] = 1
                    edgeMask[row + w + x] = 1
                }
            }
        }

        // Seed flood-fill along all 4 borders
        var head = 0
        var tail = 0
        fun seed(idx: Int) {
            if (bgReach[idx].toInt() == 0 && edgeMask[idx].toInt() == 0) {
                bgReach[idx] = 1
                queue[tail++] = idx
            }
        }
        for (x in 0 until w) {
            seed(x)
            seed((h - 1) * w + x)
        }
        for (y in 1 until h - 1) {
            seed(y * w)
            seed(y * w + (w - 1))
        }

        while (head < tail) {
            val cur = queue[head++]
            val cx = cur % w
            val cy = cur / w
            if (cx > 0) seed(cur - 1)
            if (cx < w - 1) seed(cur + 1)
            if (cy > 0) seed(cur - w)
            if (cy < h - 1) seed(cur + w)
        }

        for (i in 0 until n) {
            mask[i] = if (bgReach[i].toInt() == 0) 1 else 0
        }
    }

    private fun clearBorderRing(w: Int, h: Int, thickness: Int) {
        for (t in 0 until thickness) {
            for (x in 0 until w) {
                mask[t * w + x] = 0
                mask[(h - 1 - t) * w + x] = 0
            }
            for (y in 0 until h) {
                mask[y * w + t] = 0
                mask[y * w + (w - 1 - t)] = 0
            }
        }
    }

    private fun findBestQuadFromMask(
        w: Int,
        h: Int,
        frameAspect: Float,
        mode: ScanMode,
        previousQuad: PageQuad?,
        allowBorderTouch: Boolean
    ): Pair<PageQuad, Float>? {
        val n = w * h
        visited.fill(0)
        var bestQuad: PageQuad? = null
        var bestScore = 0f

        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val startIdx = row + x
                if (mask[startIdx].toInt() == 0 || visited[startIdx].toInt() != 0) continue

                var head = 0
                var tail = 0
                queue[tail++] = startIdx
                visited[startIdx] = 1

                var minSum = Int.MAX_VALUE
                var maxSum = Int.MIN_VALUE
                var minDiff = Int.MAX_VALUE
                var maxDiff = Int.MIN_VALUE
                var tlX = x; var tlY = y
                var trX = x; var trY = y
                var brX = x; var brY = y
                var blX = x; var blY = y
                var minX = x; var maxX = x; var minY = y; var maxY = y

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

                    if (cx > 0) {
                        val l = cur - 1
                        if (mask[l].toInt() != 0 && visited[l].toInt() == 0) { visited[l] = 1; queue[tail++] = l }
                    }
                    if (cx < w - 1) {
                        val r = cur + 1
                        if (mask[r].toInt() != 0 && visited[r].toInt() == 0) { visited[r] = 1; queue[tail++] = r }
                    }
                    if (cy > 0) {
                        val u = cur - w
                        if (mask[u].toInt() != 0 && visited[u].toInt() == 0) { visited[u] = 1; queue[tail++] = u }
                    }
                    if (cy < h - 1) {
                        val dn = cur + w
                        if (mask[dn].toInt() != 0 && visited[dn].toInt() == 0) { visited[dn] = 1; queue[tail++] = dn }
                    }
                }

                val areaRatio = tail.toFloat() / n
                if (areaRatio < 0.09f || areaRatio > 0.93f) continue

                // Reject full-frame bleed components that touch 3+ outer borders
                var bordersTouched = 0
                if (minX <= 1) bordersTouched++
                if (maxX >= w - 2) bordersTouched++
                if (minY <= 1) bordersTouched++
                if (maxY >= h - 2) bordersTouched++
                if (bordersTouched >= 3) continue
                if (!allowBorderTouch && bordersTouched >= 2) continue

                val quad = PageQuad(
                    topLeft = NormPoint(tlX.toFloat() / (w - 1), tlY.toFloat() / (h - 1)),
                    topRight = NormPoint(trX.toFloat() / (w - 1), trY.toFloat() / (h - 1)),
                    bottomRight = NormPoint(brX.toFloat() / (w - 1), brY.toFloat() / (h - 1)),
                    bottomLeft = NormPoint(blX.toFloat() / (w - 1), blY.toFloat() / (h - 1))
                )
                if (!quad.isConvex()) continue

                val quadArea = quad.areaRatio()
                if (quadArea < 0.10f) continue

                val fillRatio = (areaRatio / max(1e-4f, quadArea)).coerceIn(0f, 1.2f)
                if (fillRatio < 0.62f) continue

                val aspect = quad.aspectRatio(frameAspect)
                val aspectOk = if (mode == ScanMode.DOUBLE_PAGE_BOOK) {
                    aspect in 0.75f..2.7f
                } else {
                    aspect in 0.42f..1.95f
                }
                if (!aspectOk) continue

                val edgeScore = measureBorderGradient(w, h, quad)
                val temporalBonus = if (previousQuad != null) {
                    val delta = previousQuad.averageCornerDelta(quad)
                    (1f - (delta / 0.22f)).coerceIn(0f, 1f) * 0.14f
                } else 0f

                // Prefer clean interior quads that don't touch frame borders
                val borderPenalty = bordersTouched * 0.12f
                val areaScore = (1f - abs(quadArea - 0.50f) / 0.55f).coerceIn(0.25f, 1f)
                val fillScore = ((fillRatio.coerceAtMost(1f) - 0.50f) * 2f).coerceIn(0f, 1f)
                val totalScore = (areaScore * 0.30f) + (fillScore * 0.30f) + (edgeScore * 0.32f) + temporalBonus - borderPenalty

                if (totalScore > bestScore) {
                    bestScore = totalScore
                    bestQuad = quad
                }
            }
        }
        return if (bestQuad != null) bestQuad to bestScore else null
    }

    /**
     * Nudges each detected corner within a small +-2px window toward the peak local Sobel gradient
     * so the crop locks tightly onto the physical paper boundary.
     */
    private fun refineQuadToEdges(quad: PageQuad, w: Int, h: Int): PageQuad {
        fun snapCorner(pt: NormPoint): NormPoint {
            val cx = (pt.x * (w - 1)).toInt().coerceIn(2, w - 3)
            val cy = (pt.y * (h - 1)).toInt().coerceIn(2, h - 3)
            var bestX = cx
            var bestY = cy
            var bestG = grad[cy * w + cx]
            for (dy in -2..2) {
                val y = (cy + dy).coerceIn(1, h - 2)
                val row = y * w
                for (dx in -2..2) {
                    val x = (cx + dx).coerceIn(1, w - 2)
                    val g = grad[row + x]
                    if (g > bestG + 6) {
                        bestG = g
                        bestX = x
                        bestY = y
                    }
                }
            }
            return NormPoint(bestX.toFloat() / (w - 1), bestY.toFloat() / (h - 1))
        }
        val snapped = PageQuad(
            topLeft = snapCorner(quad.topLeft),
            topRight = snapCorner(quad.topRight),
            bottomRight = snapCorner(quad.bottomRight),
            bottomLeft = snapCorner(quad.bottomLeft)
        )
        return if (snapped.isConvex()) snapped else quad
    }

    private fun measureBorderGradient(w: Int, h: Int, quad: PageQuad): Float {
        val pts = quad.points()
        var strong = 0
        var total = 0
        for (e in 0 until 4) {
            val a = pts[e]
            val b = pts[(e + 1) % 4]
            for (s in 1..8) {
                val t = s / 9f
                val px = ((a.x + (b.x - a.x) * t) * (w - 1)).toInt().coerceIn(2, w - 3)
                val py = ((a.y + (b.y - a.y) * t) * (h - 1)).toInt().coerceIn(2, h - 3)
                // Check max gradient in 3x3 around border point
                var localMax = 0
                for (dy in -1..1) {
                    val r = (py + dy) * w
                    for (dx in -1..1) {
                        val g = grad[r + px + dx]
                        if (g > localMax) localMax = g
                    }
                }
                if (localMax >= 16) strong++
                total++
            }
        }
        return if (total == 0) 0f else strong.toFloat() / total
    }

    private fun computeOtsuThreshold(hist: IntArray, total: Int, totalSum: Long): Int {
        var sumB = 0L
        var wB = 0
        var maxVar = -1.0
        var threshold = 128
        for (t in 0 until 256) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t.toLong() * hist[t]
            val mB = sumB.toDouble() / wB
            val mF = (totalSum - sumB).toDouble() / wF
            val diff = mB - mF
            val between = wB.toDouble() * wF.toDouble() * diff * diff
            if (between > maxVar) {
                maxVar = between
                threshold = t
            }
        }
        return threshold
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

    private fun computeLaplacianVariance(luma: ByteArray, w: Int, h: Int): Float {
        val x0 = max(1, w / 6)
        val x1 = min(w - 2, (w * 5) / 6)
        val y0 = max(1, h / 6)
        val y1 = min(h - 2, (h * 5) / 6)
        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        var y = y0
        while (y <= y1) {
            val row = y * w
            var x = x0
            while (x <= x1) {
                val c = luma[row + x].toInt() and 0xFF
                val lap = (luma[row + x - 1].toInt() and 0xFF) +
                    (luma[row + x + 1].toInt() and 0xFF) +
                    (luma[row - w + x].toInt() and 0xFF) +
                    (luma[row + w + x].toInt() and 0xFF) -
                    (4 * c)
                sum += lap
                sumSq += lap.toDouble() * lap.toDouble()
                count++
                x += 2
            }
            y += 2
        }
        if (count <= 1) return 0f
        val mean = sum / count
        return max(0.0, (sumSq / count) - mean * mean).toFloat()
    }

    private fun estimateBookGutter(
        luma: ByteArray,
        w: Int,
        h: Int,
        quad: PageQuad,
        frameAspect: Float
    ): GutterEstimate {
        if (quad.aspectRatio(frameAspect) < 1.08f) {
            return GutterEstimate(xFraction = 0.5f, confidence = 0f)
        }
        val minX = (min(quad.topLeft.x, quad.bottomLeft.x) * (w - 1)).toInt().coerceIn(0, w - 1)
        val maxX = (max(quad.topRight.x, quad.bottomRight.x) * (w - 1)).toInt().coerceIn(0, w - 1)
        val minY = (min(quad.topLeft.y, quad.topRight.y) * (h - 1)).toInt().coerceIn(0, h - 1)
        val maxY = (max(quad.bottomLeft.y, quad.bottomRight.y) * (h - 1)).toInt().coerceIn(0, h - 1)
        val spanW = maxX - minX
        val spanH = maxY - minY
        if (spanW < 24 || spanH < 20) return GutterEstimate(0.5f, 0f)

        val yStart = minY + (spanH * 0.15f).toInt()
        val yEnd = maxY - (spanH * 0.15f).toInt()
        val colMeans = FloatArray(spanW)
        for (dx in 0 until spanW) {
            val x = minX + dx
            var sum = 0
            var cnt = 0
            for (y in yStart..yEnd) {
                sum += luma[y * w + x].toInt() and 0xFF
                cnt++
            }
            colMeans[dx] = if (cnt > 0) sum.toFloat() / cnt else 0f
        }

        val leftBandAvg = averageRange(colMeans, (spanW * 0.15f).toInt(), (spanW * 0.35f).toInt())
        val rightBandAvg = averageRange(colMeans, (spanW * 0.65f).toInt(), (spanW * 0.85f).toInt())
        val sideBaseline = (leftBandAvg + rightBandAvg) * 0.5f

        val midStart = (spanW * 0.38f).toInt()
        val midEnd = (spanW * 0.62f).toInt()
        var valleyIdx = spanW / 2
        var valleyVal = Float.MAX_VALUE
        for (dx in midStart..midEnd) {
            if (colMeans[dx] < valleyVal) {
                valleyVal = colMeans[dx]
                valleyIdx = dx
            }
        }

        val drop = sideBaseline - valleyVal
        val confidence = ((drop - 6f) / 28f).coerceIn(0f, 1f)
        return GutterEstimate(
            xFraction = valleyIdx.toFloat() / spanW.toFloat(),
            confidence = confidence,
            safeMarginFraction = 0.025f
        )
    }

    private fun averageRange(arr: FloatArray, from: Int, to: Int): Float {
        val a = from.coerceIn(0, arr.lastIndex)
        val b = to.coerceIn(a, arr.lastIndex)
        var sum = 0f
        for (i in a..b) sum += arr[i]
        return sum / max(1, b - a + 1)
    }
}
