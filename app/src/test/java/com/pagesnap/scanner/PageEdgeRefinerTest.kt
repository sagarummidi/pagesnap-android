package com.pagesnap.scanner

import android.graphics.Bitmap
import android.graphics.Color
import com.pagesnap.scanner.core.vision.PageEdgeRefiner
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PageEdgeRefinerTest {

    @Test
    fun detectsWhitePageOnWarmLightWoodenDeskUsingRgbChroma() {
        val w = 320
        val h = 420
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        // Warm light-tan wooden desk: high luminance (~185) AND high warm chroma (R=220, G=180, B=115)
        bmp.eraseColor(Color.rgb(220, 180, 115))

        // White/cream page inside [52..268, 48..372]: similar luma (~235) but low chroma
        val left = 52
        val right = 268
        val top = 48
        val bottom = 372
        for (y in top..bottom) {
            for (x in left..right) {
                var r = 240; var g = 238; var b = 232
                if (y % 14 == 0 && x in (left + 16)..(right - 16) && x % 5 != 0) {
                    r = 38; g = 38; b = 42
                }
                bmp.setPixel(x, y, Color.rgb(r, g, b))
            }
        }

        val quad = PageEdgeRefiner.detectAndRefineOnBitmap(bmp, isSpread = false)
        bmp.recycle()

        assertNotNull("Expected RGB+Chroma detector to locate page on warm wooden desk", quad)
        val q = quad!!
        assertTrue(q.isConvex())
        assertWithin(left.toFloat() / (w - 1), q.topLeft.x, 0.04f)
        assertWithin(top.toFloat() / (h - 1), q.topLeft.y, 0.04f)
        assertWithin(right.toFloat() / (w - 1), q.bottomRight.x, 0.04f)
        assertWithin(bottom.toFloat() / (h - 1), q.bottomRight.y, 0.04f)
    }

    @Test
    fun recoversSharpCornerEvenWhenThumbOccludesCornerTip() {
        val w = 320
        val h = 420
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(42, 40, 38))

        val left = 48
        val right = 272
        val top = 46
        val bottom = 374
        for (y in top..bottom) {
            for (x in left..right) {
                var v = 238
                if (y % 14 == 0 && x in (left + 16)..(right - 16) && x % 5 != 0) v = 35
                bmp.setPixel(x, y, Color.rgb(v, v, v))
            }
        }

        // Simulate a dark thumb/shadow covering the bottom-right corner tip (26x26px)
        for (y in (bottom - 26)..bottom) {
            for (x in (right - 26)..right) {
                bmp.setPixel(x, y, Color.rgb(55, 42, 36))
            }
        }

        val quad = PageEdgeRefiner.detectAndRefineOnBitmap(bmp, isSpread = false)
        bmp.recycle()

        assertNotNull("Expected page quad to be detected", quad)
        val q = quad!!
        assertTrue(q.isConvex())
        // Line intersection of Right and Bottom edges must recover the true sharp bottom-right corner!
        assertWithin(right.toFloat() / (w - 1), q.bottomRight.x, 0.04f)
        assertWithin(bottom.toFloat() / (h - 1), q.bottomRight.y, 0.04f)
    }

    private fun assertWithin(expected: Float, actual: Float, tol: Float) {
        assertTrue("Expected $expected +/- $tol but got $actual", abs(expected - actual) <= tol)
    }
}
