package com.pagesnap.scanner

import com.pagesnap.scanner.core.vision.PerceptualHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PerceptualHashTest {

    @Test
    fun identicalFramesHaveZeroDistance_andDifferentFramesHaveLargeDistance() {
        val w = 90
        val h = 80
        val pageA = ByteArray(w * h) { i ->
            val x = i % w
            ((x * 255) / w).toByte()
        }
        val pageB = ByteArray(w * h) { i ->
            val x = i % w
            (255 - (x * 255) / w).toByte()
        }

        val hA = PerceptualHash.computeDHash(pageA, w, h)
        val hA2 = PerceptualHash.computeDHash(pageA.copyOf(), w, h)
        val hB = PerceptualHash.computeDHash(pageB, w, h)

        assertEquals(0, PerceptualHash.hammingDistance(hA, hA2))
        assertTrue("Expected large Hamming distance for different pages", PerceptualHash.hammingDistance(hA, hB) >= 32)
    }
}
