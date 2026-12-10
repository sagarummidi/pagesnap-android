package com.pagesnap.scanner.core.vision

import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class NormPoint(val x: Float, val y: Float)

/**
 * Detected page quadrilateral in normalized upright image coordinates [0f..1f].
 * Corner order: topLeft, topRight, bottomRight, bottomLeft.
 */
data class PageQuad(
    val topLeft: NormPoint,
    val topRight: NormPoint,
    val bottomRight: NormPoint,
    val bottomLeft: NormPoint
) {
    fun points(): List<NormPoint> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    fun areaRatio(): Float {
        val pts = points()
        var sum = 0f
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            sum += (a.x * b.y) - (b.x * a.y)
        }
        return abs(sum) * 0.5f
    }

    fun isConvex(): Boolean {
        val pts = points()
        var positive = 0
        var negative = 0
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            val c = pts[(i + 2) % 4]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (cross > 1e-5f) positive++ else if (cross < -1e-5f) negative++
        }
        return (positive == 4 || negative == 4)
    }

    fun isClipped(edgeMargin: Float = 0.015f): Boolean {
        val hi = 1f - edgeMargin
        return points().any { it.x <= edgeMargin || it.x >= hi || it.y <= edgeMargin || it.y >= hi }
    }

    fun aspectRatio(frameAspect: Float = 1f): Float {
        val topW = hypot((topRight.x - topLeft.x) * frameAspect, topRight.y - topLeft.y)
        val botW = hypot((bottomRight.x - bottomLeft.x) * frameAspect, bottomRight.y - bottomLeft.y)
        val leftH = hypot((bottomLeft.x - topLeft.x) * frameAspect, bottomLeft.y - topLeft.y)
        val rightH = hypot((bottomRight.x - topRight.x) * frameAspect, bottomRight.y - topRight.y)
        val avgH = max(1e-4f, (leftH + rightH) * 0.5f)
        return ((topW + botW) * 0.5f) / avgH
    }

    fun center(): NormPoint = NormPoint(
        x = (topLeft.x + topRight.x + bottomRight.x + bottomLeft.x) * 0.25f,
        y = (topLeft.y + topRight.y + bottomRight.y + bottomLeft.y) * 0.25f
    )

    fun averageCornerDelta(other: PageQuad): Float {
        val a = points()
        val b = other.points()
        var total = 0f
        for (i in 0 until 4) {
            total += hypot(a[i].x - b[i].x, a[i].y - b[i].y)
        }
        return total * 0.25f
    }

    fun serializeNormalized(): String {
        return points().joinToString(",") {
            String.format(Locale.US, "%.4f,%.4f", it.x.coerceIn(0f, 1f), it.y.coerceIn(0f, 1f))
        }
    }

    /**
     * Expands the quadrilateral outward from its centroid by [marginFraction] (e.g. 0.025f)
     * so text near page edges is conservatively preserved.
     */
    fun expandedWithMargin(marginFraction: Float = 0.025f): PageQuad {
        val c = center()
        fun expand(pt: NormPoint): NormPoint {
            val dx = pt.x - c.x
            val dy = pt.y - c.y
            return NormPoint(
                x = (pt.x + dx * marginFraction).coerceIn(0f, 1f),
                y = (pt.y + dy * marginFraction).coerceIn(0f, 1f)
            )
        }
        return PageQuad(
            topLeft = expand(topLeft),
            topRight = expand(topRight),
            bottomRight = expand(bottomRight),
            bottomLeft = expand(bottomLeft)
        )
    }

    companion object {
        fun fullFrame(): PageQuad = PageQuad(
            topLeft = NormPoint(0f, 0f),
            topRight = NormPoint(1f, 0f),
            bottomRight = NormPoint(1f, 1f),
            bottomLeft = NormPoint(0f, 1f)
        )

        fun deserializeNormalized(raw: String?): PageQuad? {
            if (raw.isNullOrBlank()) return null
            val nums = raw.split(",").mapNotNull { it.trim().toFloatOrNull() }
            if (nums.size != 8) return null
            return PageQuad(
                topLeft = NormPoint(nums[0].coerceIn(0f, 1f), nums[1].coerceIn(0f, 1f)),
                topRight = NormPoint(nums[2].coerceIn(0f, 1f), nums[3].coerceIn(0f, 1f)),
                bottomRight = NormPoint(nums[4].coerceIn(0f, 1f), nums[5].coerceIn(0f, 1f)),
                bottomLeft = NormPoint(nums[6].coerceIn(0f, 1f), nums[7].coerceIn(0f, 1f))
            )
        }
    }
}

data class GutterEstimate(
    val xFraction: Float,
    val confidence: Float,
    val safeMarginFraction: Float = 0.02f
) {
    val isSafeToSplit: Boolean get() = confidence >= 0.55f
}

data class FrameQualityMetrics(
    val meanBrightness: Float,
    val sharpnessLaplacianVar: Float
)

data class PageDetectionResult(
    val quad: PageQuad?,
    val candidateScore: Float,
    val gutter: GutterEstimate?,
    val quality: FrameQualityMetrics,
    val dHash: Long,
    val analysisTimeMs: Float
)

/**
 * Adaptive exponential smoother: damps micro-jitter when steady, snaps rapidly on real movement.
 */
class QuadSmoother {
    private var current: PageQuad? = null

    fun reset() {
        current = null
    }

    fun update(next: PageQuad?): PageQuad? {
        if (next == null) {
            current = null
            return null
        }
        val prev = current
        if (prev == null) {
            current = next
            return next
        }
        val delta = prev.averageCornerDelta(next)
        val alpha = when {
            delta > 0.08f -> 0.72f
            delta > 0.03f -> 0.48f
            else -> 0.28f
        }
        val smoothed = PageQuad(
            topLeft = lerp(prev.topLeft, next.topLeft, alpha),
            topRight = lerp(prev.topRight, next.topRight, alpha),
            bottomRight = lerp(prev.bottomRight, next.bottomRight, alpha),
            bottomLeft = lerp(prev.bottomLeft, next.bottomLeft, alpha)
        )
        current = smoothed
        return smoothed
    }

    private fun lerp(a: NormPoint, b: NormPoint, t: Float) = NormPoint(
        x = a.x + (b.x - a.x) * t,
        y = a.y + (b.y - a.y) * t
    )
}
