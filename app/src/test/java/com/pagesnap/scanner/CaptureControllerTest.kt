package com.pagesnap.scanner

import com.pagesnap.scanner.core.camera.CaptureConfig
import com.pagesnap.scanner.core.camera.CaptureController
import com.pagesnap.scanner.core.camera.CaptureState
import com.pagesnap.scanner.core.vision.FrameQualityMetrics
import com.pagesnap.scanner.core.vision.NormPoint
import com.pagesnap.scanner.core.vision.PageDetectionResult
import com.pagesnap.scanner.core.vision.PageQuad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureControllerTest {

    private val goodQuad = PageQuad(
        topLeft = NormPoint(0.15f, 0.12f),
        topRight = NormPoint(0.85f, 0.12f),
        bottomRight = NormPoint(0.85f, 0.88f),
        bottomLeft = NormPoint(0.15f, 0.88f)
    )

    private fun result(
        quad: PageQuad? = goodQuad,
        brightness: Float = 140f,
        sharpness: Float = 85f,
        dHash: Long = 0x1111_2222_3333_4444L
    ) = PageDetectionResult(
        quad = quad,
        candidateScore = if (quad != null) 0.85f else 0f,
        gutter = null,
        quality = FrameQualityMetrics(brightness, sharpness),
        dHash = dHash,
        analysisTimeMs = 3.2f
    )

    @Test
    fun directOneSecondHoldCapturesImmediately_andPreventsDoubleCapture() {
        val controller = CaptureController(
            CaptureConfig(autoCaptureEnabled = true, stabilityWindowMs = 1000L, cooldownMs = 1400L)
        )

        val page1Hash = 0x1111_2222_3333_4444L
        val page1SlightlyShakyHash = page1Hash xor 0b111L // 3 bits drift (same page)
        val page2Hash = -0x1111_2222_3333_4445L // completely different page

        // Frame 1: user points at page
        val s1 = controller.onFrameAnalyzed(result(dHash = page1Hash), nowMs = 1000L)
        assertEquals(CaptureState.PAGE_DETECTED, s1.state)
        assertFalse(s1.shouldTriggerAutoCapture)

        // Frame 2 (500ms): holding steady
        val s2 = controller.onFrameAnalyzed(result(dHash = page1Hash), nowMs = 1500L)
        assertEquals(CaptureState.STABILIZING, s2.state)
        assertTrue(s2.stabilityProgress in 0.45f..0.55f)
        assertFalse(s2.shouldTriggerAutoCapture)

        // Frame 3 (1000ms): 1 full second -> captures immediately
        val s3 = controller.onFrameAnalyzed(result(dHash = page1Hash), nowMs = 2000L)
        assertEquals(CaptureState.READY, s3.state)
        assertTrue(s3.shouldTriggerAutoCapture)

        // Back-to-back analysis frame BEFORE takePicture() callback must NOT double-trigger
        val raceFrame = controller.onFrameAnalyzed(result(dHash = page1Hash), nowMs = 2040L)
        assertEquals(CaptureState.CAPTURING, raceFrame.state)
        assertFalse(raceFrame.shouldTriggerAutoCapture)

        // Complete capture
        controller.onCaptureCompleted(capturedHash = page1Hash, nowMs = 2100L)

        // Even after cooldown expires, holding the SAME page (even with slight jitter) must NEVER re-capture
        val samePageAfterCooldown = controller.onFrameAnalyzed(result(dHash = page1SlightlyShakyHash), nowMs = 5000L)
        assertEquals(CaptureState.WAITING_FOR_NEXT_PAGE, samePageAfterCooldown.state)
        assertFalse(samePageAfterCooldown.shouldTriggerAutoCapture)

        // 1 or 2 changed frames are not enough to unlock; 3 consecutive changed frames unlock cleanly
        assertEquals(CaptureState.WAITING_FOR_NEXT_PAGE, controller.onFrameAnalyzed(result(dHash = page2Hash), nowMs = 5100L).state)
        assertEquals(CaptureState.WAITING_FOR_NEXT_PAGE, controller.onFrameAnalyzed(result(dHash = page2Hash), nowMs = 5200L).state)
        val unlocked = controller.onFrameAnalyzed(result(dHash = page2Hash), nowMs = 5300L)
        assertEquals(CaptureState.STABILIZING, unlocked.state)
        assertFalse(unlocked.shouldTriggerAutoCapture)

        // If user points back at page 1 after unlocking, it STILL refuses to double-capture page 1
        val backToPage1 = controller.onFrameAnalyzed(result(dHash = page1SlightlyShakyHash), nowMs = 5400L)
        assertEquals(CaptureState.WAITING_FOR_NEXT_PAGE, backToPage1.state)
        assertFalse(backToPage1.shouldTriggerAutoCapture)

        // Holding steady on genuinely new page 2 for 1 second captures page 2
        controller.onFrameAnalyzed(result(dHash = page2Hash), nowMs = 5500L)
        controller.onFrameAnalyzed(result(dHash = page2Hash), nowMs = 5600L)
        val p2Start = controller.onFrameAnalyzed(result(dHash = page2Hash), nowMs = 5700L)
        assertFalse(p2Start.shouldTriggerAutoCapture)
        val p2Capture = controller.onFrameAnalyzed(result(dHash = page2Hash), nowMs = 6750L)
        assertTrue(p2Capture.shouldTriggerAutoCapture)
    }

    @Test
    fun neverNagsForCloseUpOrClippedOrFullFramePages_onlyBlocksPitchDark() {
        val controller = CaptureController(CaptureConfig(autoCaptureEnabled = true, stabilityWindowMs = 1000L))

        // Pitch-dark covered lens still warns
        val dark = controller.onFrameAnalyzed(result(brightness = 12f), nowMs = 100L)
        assertEquals(CaptureState.LOW_LIGHT, dark.state)
        assertFalse(dark.shouldTriggerAutoCapture)

        // Close-up page touching frame edges (formerly PAGE_CLIPPED) or full-frame (quad == null)
        // with low sharpness still captures smoothly after 1s hold without nagging!
        val edgeQuad = PageQuad(
            topLeft = NormPoint(0.001f, 0.001f),
            topRight = NormPoint(0.999f, 0.001f),
            bottomRight = NormPoint(0.999f, 0.999f),
            bottomLeft = NormPoint(0.001f, 0.999f)
        )
        val f1 = controller.onFrameAnalyzed(result(quad = edgeQuad, sharpness = 5f, dHash = 0x5555L), nowMs = 1000L)
        assertFalse("Should not nag with PAGE_CLIPPED", f1.state == CaptureState.PAGE_CLIPPED)
        assertFalse("Should not nag with TOO_BLURRY", f1.state == CaptureState.TOO_BLURRY)

        val f2 = controller.onFrameAnalyzed(result(quad = null, sharpness = 5f, dHash = 0x5555L), nowMs = 2050L)
        assertTrue("Expected direct 1s capture even when page fills frame", f2.shouldTriggerAutoCapture)
    }

    @Test
    fun manualModeNeverAutoTriggersCapture() {
        val controller = CaptureController(CaptureConfig(autoCaptureEnabled = false, stabilityWindowMs = 200L))
        controller.onFrameAnalyzed(result(), nowMs = 1000L)
        val s2 = controller.onFrameAnalyzed(result(), nowMs = 2500L)
        assertEquals(CaptureState.PAGE_DETECTED, s2.state)
        assertFalse(s2.shouldTriggerAutoCapture)
    }
}
