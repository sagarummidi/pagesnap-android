package com.pagesnap.scanner

import android.graphics.Bitmap
import android.graphics.Color
import com.pagesnap.scanner.core.data.model.EnhancementProfile
import com.pagesnap.scanner.core.vision.ImageEnhancer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImageEnhancerTest {

    private fun makeShadowedPageWithInkAndColorDiagram(): Bitmap {
        val w = 240
        val h = 300
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) {
            for (x in 0 until w) {
                // Simulate warm paper with left-to-right shadow gradient
                val shade = (165 + (x * 65) / w).coerceIn(140, 235)
                bmp.setPixel(x, y, Color.rgb(shade, (shade * 0.97f).toInt(), (shade * 0.90f).toInt()))
            }
        }
        // Thin dark printed text stroke at y=80
        for (x in 40..200) {
            bmp.setPixel(x, 80, Color.rgb(25, 25, 25))
            bmp.setPixel(x, 81, Color.rgb(30, 30, 30))
        }
        // Faint pencil stroke at y=140
        for (x in 40..200) {
            bmp.setPixel(x, 140, Color.rgb(115, 115, 115))
        }
        // Blue diagram block at (100..140, 200..230)
        for (y in 200..230) {
            for (x in 100..140) {
                bmp.setPixel(x, y, Color.rgb(30, 100, 210))
            }
        }
        return bmp
    }

    @Test
    fun allFourProfilesPreserveContentAndDifferAppropriately() {
        val src = makeShadowedPageWithInkAndColorDiagram()

        // 1. ORIGINAL_COLOR preserves blue color diagram
        val orig = ImageEnhancer.enhance(src, EnhancementProfile.ORIGINAL_COLOR)
        val bluePx = orig.getPixel(120, 215)
        assertTrue("Expected blue channel > red channel in ORIGINAL_COLOR", Color.blue(bluePx) > Color.red(bluePx) + 80)

        // 2. GRAYSCALE produces monochrome channels and keeps text dark
        val gray = ImageEnhancer.enhance(src, EnhancementProfile.GRAYSCALE)
        val gPx = gray.getPixel(120, 215)
        assertEquals(Color.red(gPx), Color.green(gPx))
        assertEquals(Color.green(gPx), Color.blue(gPx))
        assertTrue("Expected dark printed stroke in GRAYSCALE", Color.red(gray.getPixel(120, 80)) < 70)

        // 3. BLACK_AND_WHITE whitens shadowed background while keeping thin printed stroke dark
        val bw = ImageEnhancer.enhance(src, EnhancementProfile.BLACK_AND_WHITE)
        assertTrue("Expected shadowed paper whitened in B&W", Color.red(bw.getPixel(20, 20)) >= 240)
        assertTrue("Expected thin printed stroke preserved in B&W", Color.red(bw.getPixel(120, 80)) < 80)

        // 4. NOTES keeps faint pencil stroke clearly darker than surrounding paper
        val notes = ImageEnhancer.enhance(src, EnhancementProfile.NOTES)
        val pencilLum = Color.red(notes.getPixel(120, 140))
        val paperLum = Color.red(notes.getPixel(120, 120))
        assertTrue("Expected faint pencil stroke preserved in NOTES ($pencilLum vs $paperLum)", paperLum - pencilLum >= 45)

        listOf(src, orig, gray, bw, notes).forEach { it.recycle() }
    }
}
