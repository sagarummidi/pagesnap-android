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
