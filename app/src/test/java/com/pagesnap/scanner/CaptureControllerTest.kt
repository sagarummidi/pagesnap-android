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
    fun fullAutoCaptureCycle_andDuplicatePreventionUntilPageTurns() {
        val controller = CaptureController(
            CaptureConfig(autoCaptureEnabled = true, stabilityWindowMs = 600L, cooldownMs = 1000L)
        )

        // Frame 1: page detected
        val s1 = controller.onFrameAnalyzed(result(), nowMs = 1000L)
        assertEquals(CaptureState.PAGE_DETECTED, s1.state)
        assertFalse(s1.shouldTriggerAutoCapture)

        // Frame 2: stabilizing
        val s2 = controller.onFrameAnalyzed(result(), nowMs = 1300L)
        assertEquals(CaptureState.STABILIZING, s2.state)
        assertTrue(s2.stabilityProgress in 0.4f..0.6f)
        assertFalse(s2.shouldTriggerAutoCapture)

        // Frame 3: ready -> triggers auto-capture
        val s3 = controller.onFrameAnalyzed(result(), nowMs = 1700L)
        assertEquals(CaptureState.READY, s3.state)
        assertTrue(s3.shouldTriggerAutoCapture)

        // Capture lifecycle
        controller.onCaptureStarted()
        controller.onCaptureCompleted(capturedHash = 0x1111_2222_3333_4444L, nowMs = 1750L)

        // Even after cooldown expires, holding the SAME page must NOT re-capture
        val s4 = controller.onFrameAnalyzed(result(dHash = 0x1111_2222_3333_4444L), nowMs = 3500L)
        assertEquals(CaptureState.WAITING_FOR_NEXT_PAGE, s4.state)
        assertFalse(s4.shouldTriggerAutoCapture)

        // Once the user turns the page (dHash changes significantly), scanner unlocks
        val s5 = controller.onFrameAnalyzed(result(dHash = -0x1111_2222_3333_4445L), nowMs = 3600L)
        assertEquals(CaptureState.STABILIZING, s5.state)
        assertFalse(s5.shouldTriggerAutoCapture)
    }

    @Test
    fun entersRecoveryStatesForLowLightBlurAndClippedPage() {
        val controller = CaptureController()

        val dark = controller.onFrameAnalyzed(result(brightness = 18f), nowMs = 100L)
        assertEquals(CaptureState.LOW_LIGHT, dark.state)

        val blurry = controller.onFrameAnalyzed(result(sharpness = 4f), nowMs = 200L)
        assertEquals(CaptureState.TOO_BLURRY, blurry.state)

        val clippedQuad = PageQuad(
            topLeft = NormPoint(0.002f, 0.1f),
            topRight = NormPoint(0.90f, 0.1f),
            bottomRight = NormPoint(0.90f, 0.9f),
            bottomLeft = NormPoint(0.05f, 0.9f)
        )
        val clipped = controller.onFrameAnalyzed(result(quad = clippedQuad), nowMs = 300L)
        assertEquals(CaptureState.PAGE_CLIPPED, clipped.state)
    }

    @Test
    fun manualModeNeverAutoTriggersCapture() {
        val controller = CaptureController(CaptureConfig(autoCaptureEnabled = false, stabilityWindowMs = 200L))
        controller.onFrameAnalyzed(result(), nowMs = 1000L)
        val s2 = controller.onFrameAnalyzed(result(), nowMs = 2000L)
        assertEquals(CaptureState.PAGE_DETECTED, s2.state)
        assertFalse(s2.shouldTriggerAutoCapture)
    }
}
