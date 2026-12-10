package com.pagesnap.scanner.core.vision

import com.pagesnap.scanner.core.data.model.ScanMode
import kotlin.math.abs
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
 * Deterministic, conventional computer-vision page detector operating directly on downscaled Y-plane luma.
 * Pre-allocates working arrays to avoid GC churn at 15-30 FPS on low/mid-range Android devices.
 */
class YPlanePageDetector : PageDetector {

    private var bufSize = 0
    private var mask = ByteArray(0)
    private var visited = ByteArray(0)
    private var queue = IntArray(0)
    private var compPixels = IntArray(0)
    private val hist = IntArray(256)

    private fun ensureBuffers(n: Int) {
        if (bufSize < n) {
            bufSize = n
            mask = ByteArray(n)
            visited = ByteArray(n)
            queue = IntArray(n)
            compPixels = IntArray(n)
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

        // 1. Histogram + brightness + center Laplacian sharpness variance
        var lumSum = 0L
        for (i in 0 until n) {
            val v = luma[i].toInt() and 0xFF
            hist[v]++
            lumSum += v
        }
        val meanBrightness = lumSum.toFloat() / n
        val sharpness = computeLaplacianVariance(luma, w, h)
        val dHash = PerceptualHash.computeDHash(luma, w, h)

        // 2. Otsu adaptive threshold to segment bright book paper from darker background
        val otsu = computeOtsuThreshold(hist, n, lumSum)
        val thresh = otsu.coerceIn(55, 220)

        for (i in 0 until n) {
            mask[i] = if ((luma[i].toInt() and 0xFF) >= thresh) 1 else 0
            visited[i] = 0
        }

        // 3. Connected components BFS with multi-factor candidate scoring (never blindly picking largest)
        var bestQuad: PageQuad? = null
        var bestScore = 0f
        val frameAspect = w.toFloat() / h.toFloat()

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

                while (head < tail) {
                    val cur = queue[head++]
                    compPixels[head - 1] = cur
                    val cx = cur % w
                    val cy = cur / w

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

                val pixelCount = tail
                val areaRatio = pixelCount.toFloat() / n
                if (areaRatio < 0.10f || areaRatio > 0.94f) continue

                val quad = PageQuad(
                    topLeft = NormPoint(tlX.toFloat() / (w - 1), tlY.toFloat() / (h - 1)),
                    topRight = NormPoint(trX.toFloat() / (w - 1), trY.toFloat() / (h - 1)),
                    bottomRight = NormPoint(brX.toFloat() / (w - 1), brY.toFloat() / (h - 1)),
                    bottomLeft = NormPoint(blX.toFloat() / (w - 1), blY.toFloat() / (h - 1))
                )
                if (!quad.isConvex()) continue

                val quadArea = quad.areaRatio()
                if (quadArea < 0.12f) continue

                // Rectangularity / fill ratio: true pages fill most of their 4-corner quad
                val fillRatio = (areaRatio / max(1e-4f, quadArea)).coerceIn(0f, 1.2f)
                if (fillRatio < 0.65f) continue

                // Aspect ratio score
                val aspect = quad.aspectRatio(frameAspect)
                val aspectOk = if (mode == ScanMode.DOUBLE_PAGE_BOOK) {
                    aspect in 0.85f..2.6f
                } else {
                    aspect in 0.45f..1.85f
                }
                if (!aspectOk) continue

                // Edge continuity along the 4 sides (gradient contrast against background)
                val edgeScore = measureBorderContrast(luma, w, h, quad)

                // Temporal bonus if close to previously tracked quad
                val temporalBonus = if (previousQuad != null) {
                    val delta = previousQuad.averageCornerDelta(quad)
                    (1f - (delta / 0.20f)).coerceIn(0f, 1f) * 0.15f
                } else 0f

                val areaScore = (1f - abs(quadArea - 0.52f) / 0.52f).coerceIn(0.2f, 1f)
                val fillScore = (fillRatio.coerceAtMost(1f) - 0.5f) * 2f
                val totalScore = (areaScore * 0.35f) + (fillScore * 0.30f) + (edgeScore * 0.25f) + temporalBonus

                if (totalScore > bestScore) {
                    bestScore = totalScore
                    bestQuad = quad
                }
            }
        }

        // 4. Optional double-page spine/gutter estimation
        val gutter = if (mode == ScanMode.DOUBLE_PAGE_BOOK && bestQuad != null) {
            estimateBookGutter(luma, w, h, bestQuad, frameAspect)
        } else {
            null
        }

        return PageDetectionResult(
            quad = if (bestScore >= 0.35f) bestQuad else null,
            candidateScore = bestScore,
            gutter = gutter,
            quality = FrameQualityMetrics(
                meanBrightness = meanBrightness,
                sharpnessLaplacianVar = sharpness
            ),
            dHash = dHash,
            analysisTimeMs = (System.nanoTime() - startNs) / 1_000_000f
        )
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

    private fun measureBorderContrast(luma: ByteArray, w: Int, h: Int, quad: PageQuad): Float {
        val pts = quad.points()
        var strongSamples = 0
        var totalSamples = 0
        for (e in 0 until 4) {
            val a = pts[e]
            val b = pts[(e + 1) % 4]
            for (s in 1..6) {
                val t = s / 7f
                val px = ((a.x + (b.x - a.x) * t) * (w - 1)).toInt().coerceIn(2, w - 3)
                val py = ((a.y + (b.y - a.y) * t) * (h - 1)).toInt().coerceIn(2, h - 3)
                val gx = abs((luma[py * w + px + 2].toInt() and 0xFF) - (luma[py * w + px - 2].toInt() and 0xFF))
                val gy = abs((luma[(py + 2) * w + px].toInt() and 0xFF) - (luma[(py - 2) * w + px].toInt() and 0xFF))
                if (max(gx, gy) >= 18) strongSamples++
                totalSamples++
            }
        }
        return if (totalSamples == 0) 0f else strongSamples.toFloat() / totalSamples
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
