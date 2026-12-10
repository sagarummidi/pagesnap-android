package com.pagesnap.scanner

import com.pagesnap.scanner.core.data.model.ScanMode
import com.pagesnap.scanner.core.vision.YFrame
import com.pagesnap.scanner.core.vision.YPlanePageDetector
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class YPlanePageDetectorTest {

    private fun makeSyntheticPageFrame(
        w: Int = 160,
        h: Int = 120,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        addSpineShadow: Boolean = false,
        darkRoom: Boolean = false
    ): YFrame {
        val bg = if (darkRoom) 8 else 32
        val paper = if (darkRoom) 24 else 232
        val ink = if (darkRoom) 12 else 45
        val buf = ByteArray(w * h) { bg.toByte() }
        val midX = (left + right) / 2

        for (y in top..bottom) {
            for (x in left..right) {
                var v = paper
                // Add crisp synthetic printed text rows so sharpness variance is realistic
                if (y % 6 == 0 && x in (left + 8)..(right - 8) && (x % 4 != 0)) {
                    v = ink
                }
                if (addSpineShadow) {
                    val d = abs(x - midX)
                    if (d < 8) {
                        v = (v - (8 - d) * 14).coerceAtLeast(35)
                    }
                }
                buf[y * w + x] = v.toByte()
            }
        }
        return YFrame(w, h, buf)
    }

    @Test
    fun detectsSinglePageCornersAccurately() {
        val detector = YPlanePageDetector()
        val frame = makeSyntheticPageFrame(w = 160, h = 120, left = 36, top = 16, right = 124, bottom = 104)
        val result = detector.detect(frame, ScanMode.SINGLE_PAGE)

        assertNotNull("Expected page quad to be detected", result.quad)
        val q = result.quad!!
        assertTrue(q.isConvex())
        assertEqualsWithin(36f / 159f, q.topLeft.x, 0.05f)
        assertEqualsWithin(16f / 119f, q.topLeft.y, 0.05f)
        assertEqualsWithin(124f / 159f, q.bottomRight.x, 0.05f)
        assertEqualsWithin(104f / 119f, q.bottomRight.y, 0.05f)
        assertTrue("Expected sharp text variance", result.quality.sharpnessLaplacianVar > 20f)
        assertTrue("Expected fast analysis (<50ms on JVM)", result.analysisTimeMs < 50f)
    }

    @Test
    fun detectsWhitePageOnLightBeigeDeskWithoutFalseClipping() {
        val w = 160
        val h = 120
        val buf = ByteArray(w * h) { 175.toByte() } // light beige desk
        val left = 32
        val right = 128
        val top = 16
        val bottom = 104

        // Draw subtle dark book-edge shadow around the page border (realistic book thickness)
        for (y in (top - 2)..(bottom + 2)) {
            for (x in (left - 2)..(right + 2)) {
                buf[y * w + x] = 65.toByte()
            }
        }
        for (y in top..bottom) {
            for (x in left..right) {
                var v = 232
                if (y % 6 == 0 && x in (left + 8)..(right - 8) && (x % 4 != 0)) {
                    v = 55
                }
                buf[y * w + x] = v.toByte()
            }
        }

        val detector = YPlanePageDetector()
        val result = detector.detect(YFrame(w, h, buf), ScanMode.SINGLE_PAGE)
        assertNotNull("Expected page on light desk to be detected", result.quad)
        val q = result.quad!!
        assertTrue(q.isConvex())
        assertFalse("Fully visible page must not be flagged as clipped", q.isClipped(0.01f))
        assertEqualsWithin(left.toFloat() / (w - 1), q.topLeft.x, 0.06f)
        assertEqualsWithin(right.toFloat() / (w - 1), q.bottomRight.x, 0.06f)
    }

    @Test
    fun doesNotBleedToFrameBorderWhenDeskHasBrightGlarePatch() {
        val w = 160
        val h = 120
        val buf = ByteArray(w * h) { 50.toByte() }
        // Bright glare touching top and left edges of the camera frame
        for (y in 0..35) {
            for (x in 0..40) {
                buf[y * w + x] = 240.toByte()
            }
        }
        // Actual page cleanly inside frame
        val left = 45
        val right = 132
        val top = 20
        val bottom = 104
        for (y in top..bottom) {
            for (x in left..right) {
                var v = 230
                if (y % 7 == 0 && x in (left + 6)..(right - 6) && x % 3 != 0) v = 40
                buf[y * w + x] = v.toByte()
            }
        }

        val detector = YPlanePageDetector()
        val result = detector.detect(YFrame(w, h, buf), ScanMode.SINGLE_PAGE)
        assertNotNull("Expected interior page to be detected despite desk glare", result.quad)
        val q = result.quad!!
        assertFalse("Page must not be flagged as clipped due to desk glare", q.isClipped(0.01f))
        assertEqualsWithin(left.toFloat() / (w - 1), q.topLeft.x, 0.06f)
        assertEqualsWithin(right.toFloat() / (w - 1), q.bottomRight.x, 0.06f)
    }

    @Test
    fun detectsTiltedTrapezoidalPage() {
        val w = 160
        val h = 120
        val buf = ByteArray(w * h) { 30.toByte() }
        // Perspective trapezoid: narrower at top, wider at bottom
        for (y in 18..102) {
            val t = (y - 18f) / (102f - 18f)
            val lx = (44f - 16f * t).toInt()
            val rx = (116f + 16f * t).toInt()
            for (x in lx..rx) {
                var v = 228
                if (y % 6 == 0 && x in (lx + 6)..(rx - 6) && x % 4 != 0) v = 45
                buf[y * w + x] = v.toByte()
            }
        }

        val detector = YPlanePageDetector()
        val result = detector.detect(YFrame(w, h, buf), ScanMode.SINGLE_PAGE)
        assertNotNull("Expected trapezoidal page to be detected", result.quad)
        val q = result.quad!!
        assertTrue(q.isConvex())
        assertTrue("Expected top edge narrower than bottom edge", (q.topRight.x - q.topLeft.x) < (q.bottomRight.x - q.bottomLeft.x))
    }

    @Test
    fun detectsDoublePageGutterWhenSpineShadowPresent_andFallsBackSafelyWhenAbsent() {
        val detector = YPlanePageDetector()
        val spreadWithSpine = makeSyntheticPageFrame(
            w = 180, h = 120, left = 18, top = 18, right = 162, bottom = 102, addSpineShadow = true
        )
        val resWithSpine = detector.detect(spreadWithSpine, ScanMode.DOUBLE_PAGE_BOOK)
        assertNotNull(resWithSpine.quad)
        assertNotNull(resWithSpine.gutter)
        assertTrue("Expected confident gutter split", resWithSpine.gutter!!.isSafeToSplit)
        assertEqualsWithin(0.50f, resWithSpine.gutter!!.xFraction, 0.08f)

        val spreadWithoutSpine = makeSyntheticPageFrame(
            w = 180, h = 120, left = 18, top = 18, right = 162, bottom = 102, addSpineShadow = false
        )
        val resNoSpine = detector.detect(spreadWithoutSpine, ScanMode.DOUBLE_PAGE_BOOK)
        assertNotNull(resNoSpine.quad)
        assertNotNull(resNoSpine.gutter)
        assertFalse("Expected unsafe split fallback when no spine shadow exists", resNoSpine.gutter!!.isSafeToSplit)
    }

    @Test
    fun reportsLowBrightnessInDarkRoom() {
        val detector = YPlanePageDetector()
        val darkFrame = makeSyntheticPageFrame(left = 36, top = 16, right = 124, bottom = 104, darkRoom = true)
        val result = detector.detect(darkFrame, ScanMode.SINGLE_PAGE)
        assertTrue("Expected low mean brightness", result.quality.meanBrightness < 30f)
    }

    private fun assertEqualsWithin(expected: Float, actual: Float, tol: Float) {
        assertTrue("Expected $expected +/- $tol but got $actual", abs(expected - actual) <= tol)
    }
}
