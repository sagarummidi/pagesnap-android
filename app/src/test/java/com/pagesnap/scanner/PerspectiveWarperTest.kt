package com.pagesnap.scanner

import android.graphics.Bitmap
import android.graphics.Color
import com.pagesnap.scanner.core.vision.NormPoint
import com.pagesnap.scanner.core.vision.PageQuad
import com.pagesnap.scanner.core.vision.PerspectiveWarper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PerspectiveWarperTest {

    @Test
    fun warpFlattensSubregionAndPreservesInteriorContent() {
        val src = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)
        src.eraseColor(Color.rgb(25, 25, 25)) // Dark desk

        // Draw a white page in [80..320, 45..255] with a dark text bar in the middle
        for (y in 45..255) {
            for (x in 80..320) {
                src.setPixel(x, y, Color.rgb(242, 240, 235))
            }
        }
        for (y in 135..165) {
            for (x in 140..260) {
                src.setPixel(x, y, Color.rgb(20, 20, 20))
            }
        }

        val quad = PageQuad(
            topLeft = NormPoint(80f / 399f, 45f / 299f),
            topRight = NormPoint(320f / 399f, 45f / 299f),
            bottomRight = NormPoint(320f / 399f, 255f / 299f),
            bottomLeft = NormPoint(80f / 399f, 255f / 299f)
        )

        val warped = PerspectiveWarper.warp(src, quad, conservativeMargin = 0f, maxLongSide = 512)
        assertEquals(240, warped.width)
        assertEquals(210, warped.height)

        // Center of warped image should hit the dark text bar; upper-left margin should be bright paper
        val centerPixel = warped.getPixel(warped.width / 2, warped.height / 2)
        val marginPixel = warped.getPixel(20, 20)
        assertTrue("Expected dark text bar at center", Color.red(centerPixel) < 50)
        assertTrue("Expected bright paper in page margin", Color.red(marginPixel) > 210)

        warped.recycle()
        src.recycle()
    }
}
