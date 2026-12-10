package com.pagesnap.scanner.core.camera

import com.pagesnap.scanner.core.data.model.QualityFlag
import com.pagesnap.scanner.core.vision.GutterEstimate
import com.pagesnap.scanner.core.vision.PageDetectionResult
import com.pagesnap.scanner.core.vision.PageQuad
import com.pagesnap.scanner.core.vision.PerceptualHash
import com.pagesnap.scanner.core.vision.QuadSmoother

enum class CaptureState {
    SEARCHING,
    PAGE_DETECTED,
    STABILIZING,
    READY,
    CAPTURING,
    CAPTURED,
    WAITING_FOR_NEXT_PAGE,
    LOW_LIGHT,
    TOO_BLURRY,
    PAGE_CLIPPED,
    OCCLUDED,
    CAMERA_ERROR
}

data class CaptureConfig(
    val autoCaptureEnabled: Boolean = true,
    val stabilityWindowMs: Long = 650L,
    val cooldownMs: Long = 1200L,
    val maxCornerDelta: Float = 0.022f,
    val minBrightness: Float = 38f,
    val minSharpnessVar: Float = 12f,
    val minPageTurnHamming: Int = 9,
    val clipEdgeMargin: Float = 0.004f
)

data class CaptureUiSnapshot(
    val state: CaptureState,
    val guidance: String,
    val smoothedQuad: PageQuad?,
    val gutter: GutterEstimate?,
    val stabilityProgress: Float,
    val shouldTriggerAutoCapture: Boolean,
    val qualityFlags: Set<QualityFlag>
)

/**
 * Deterministic state machine controlling live page-capture readiness,
 * duplicate prevention (via dHash), and actionable user guidance.
 */
class CaptureController(
    private var config: CaptureConfig = CaptureConfig()
) {
    private val smoother = QuadSmoother()
    private var state: CaptureState = CaptureState.SEARCHING
    private var lastSmoothedQuad: PageQuad? = null
    private var stableSinceMs: Long = 0L
    private var cooldownUntilMs: Long = 0L
    private var lastCapturedHash: Long? = null
    private var pagesAwayCount: Int = 0

    fun updateConfig(newConfig: CaptureConfig) {
        config = newConfig
    }

    fun currentQuad(): PageQuad? = lastSmoothedQuad

    fun onCameraError(): CaptureUiSnapshot {
        state = CaptureState.CAMERA_ERROR
        smoother.reset()
        lastSmoothedQuad = null
        return CaptureUiSnapshot(
            state = state,
            guidance = "Camera error — tap Retry or Import Image",
            smoothedQuad = null,
            gutter = null,
            stabilityProgress = 0f,
            shouldTriggerAutoCapture = false,
            qualityFlags = emptySet()
        )
    }

    fun onCaptureStarted() {
        state = CaptureState.CAPTURING
        stableSinceMs = 0L
    }

    fun onCaptureCompleted(capturedHash: Long?, nowMs: Long) {
        state = CaptureState.CAPTURED
        lastCapturedHash = capturedHash
        cooldownUntilMs = nowMs + config.cooldownMs
        stableSinceMs = 0L
        pagesAwayCount = 0
    }

    fun onCaptureFailed(nowMs: Long) {
        state = CaptureState.SEARCHING
        cooldownUntilMs = nowMs + 400L
        stableSinceMs = 0L
    }

    private fun isTrulyClipped(quad: PageQuad?): Boolean {
        if (quad == null) return false
        val hardMargin = config.clipEdgeMargin.coerceAtMost(0.004f)
        val hardHi = 1f - hardMargin
        val softMargin = (config.clipEdgeMargin * 2f).coerceAtMost(0.008f)
        val softHi = 1f - softMargin

        var hardHits = 0
        var softHits = 0
        for (pt in quad.points()) {
            if (pt.x <= hardMargin || pt.x >= hardHi || pt.y <= hardMargin || pt.y >= hardHi) {
                hardHits++
            }
            if (pt.x <= softMargin || pt.x >= softHi || pt.y <= softMargin || pt.y >= softHi) {
                softHits++
            }
        }
        return hardHits >= 1 || softHits >= 2
    }

    fun onFrameAnalyzed(result: PageDetectionResult, nowMs: Long): CaptureUiSnapshot {
        if (state == CaptureState.CAPTURING) {
            return CaptureUiSnapshot(
                state = CaptureState.CAPTURING,
                guidance = "Capturing...",
                smoothedQuad = lastSmoothedQuad,
                gutter = result.gutter,
                stabilityProgress = 1f,
                shouldTriggerAutoCapture = false,
                qualityFlags = emptySet()
            )
        }

        val prevQuad = lastSmoothedQuad
        val smoothed = smoother.update(result.quad)
        lastSmoothedQuad = smoothed

        val flags = mutableSetOf<QualityFlag>()
        if (result.quality.meanBrightness < config.minBrightness) flags += QualityFlag.LOW_LIGHT
        if (result.quality.sharpnessLaplacianVar < config.minSharpnessVar) flags += QualityFlag.BLURRY
        val isClipped = isTrulyClipped(result.quad) || isTrulyClipped(smoothed)
        if (isClipped) flags += QualityFlag.CLIPPED

        // Handle post-capture cooldown & page-turn wait so the same page is never captured twice
        if (state == CaptureState.CAPTURED || state == CaptureState.WAITING_FOR_NEXT_PAGE) {
            state = CaptureState.WAITING_FOR_NEXT_PAGE
            val pageLeft = smoothed == null
            if (pageLeft) {
                pagesAwayCount++
            }
            val hashChanged = lastCapturedHash != null &&
                PerceptualHash.hammingDistance(lastCapturedHash!!, result.dHash) >= config.minPageTurnHamming

            if (nowMs >= cooldownUntilMs && (pagesAwayCount >= 2 || hashChanged)) {
                state = CaptureState.SEARCHING
                lastCapturedHash = null
                pagesAwayCount = 0
                stableSinceMs = 0L
            } else {
                return CaptureUiSnapshot(
                    state = CaptureState.WAITING_FOR_NEXT_PAGE,
                    guidance = "Captured! Turn to the next page",
                    smoothedQuad = smoothed,
                    gutter = result.gutter,
                    stabilityProgress = 0f,
                    shouldTriggerAutoCapture = false,
                    qualityFlags = flags
                )
            }
        }

        // Check environmental & framing blockers
        if (result.quality.meanBrightness < config.minBrightness) {
            state = CaptureState.LOW_LIGHT
            stableSinceMs = 0L
            return CaptureUiSnapshot(
                state = state,
                guidance = "More light needed — turn on flash or move to brighter spot",
                smoothedQuad = smoothed,
                gutter = result.gutter,
                stabilityProgress = 0f,
                shouldTriggerAutoCapture = false,
                qualityFlags = flags
            )
        }

        if (smoothed == null) {
            state = CaptureState.SEARCHING
            stableSinceMs = 0L
            return CaptureUiSnapshot(
                state = state,
                guidance = "Point camera at a book or document page",
                smoothedQuad = null,
                gutter = null,
                stabilityProgress = 0f,
                shouldTriggerAutoCapture = false,
                qualityFlags = flags
            )
        }

        if (isClipped) {
            state = CaptureState.PAGE_CLIPPED
            stableSinceMs = 0L
            return CaptureUiSnapshot(
                state = state,
                guidance = "Page not fully visible — pull phone back slightly",
                smoothedQuad = smoothed,
                gutter = result.gutter,
                stabilityProgress = 0f,
                shouldTriggerAutoCapture = false,
                qualityFlags = flags
            )
        }

        if (result.quality.sharpnessLaplacianVar < config.minSharpnessVar) {
            state = CaptureState.TOO_BLURRY
            stableSinceMs = 0L
            return CaptureUiSnapshot(
                state = state,
                guidance = "Image blurry — hold steady to focus",
                smoothedQuad = smoothed,
                gutter = result.gutter,
                stabilityProgress = 0f,
                shouldTriggerAutoCapture = false,
                qualityFlags = flags
            )
        }

        if (!config.autoCaptureEnabled) {
            state = CaptureState.PAGE_DETECTED
            stableSinceMs = 0L
            return CaptureUiSnapshot(
                state = state,
                guidance = "Page detected — tap shutter to capture",
                smoothedQuad = smoothed,
                gutter = result.gutter,
                stabilityProgress = 0f,
                shouldTriggerAutoCapture = false,
                qualityFlags = flags
            )
        }

        // Evaluate temporal stability
        if (prevQuad == null) {
            stableSinceMs = nowMs
            state = CaptureState.PAGE_DETECTED
            return CaptureUiSnapshot(
                state = state,
                guidance = "Page detected — hold steady",
                smoothedQuad = smoothed,
                gutter = result.gutter,
                stabilityProgress = 0f,
                shouldTriggerAutoCapture = false,
                qualityFlags = flags
            )
        }
        val moveDelta = prevQuad.averageCornerDelta(smoothed)
        if (moveDelta <= config.maxCornerDelta) {
            if (stableSinceMs == 0L) {
                stableSinceMs = nowMs
                state = CaptureState.PAGE_DETECTED
            }
            val elapsed = nowMs - stableSinceMs
            val progress = (elapsed.toFloat() / config.stabilityWindowMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
            return if (progress >= 1f) {
                state = CaptureState.READY
                CaptureUiSnapshot(
                    state = CaptureState.READY,
                    guidance = "Ready — capturing...",
                    smoothedQuad = smoothed,
                    gutter = result.gutter,
                    stabilityProgress = 1f,
                    shouldTriggerAutoCapture = true,
                    qualityFlags = flags
                )
            } else {
                state = CaptureState.STABILIZING
                CaptureUiSnapshot(
                    state = CaptureState.STABILIZING,
                    guidance = "Hold steady...",
                    smoothedQuad = smoothed,
                    gutter = result.gutter,
                    stabilityProgress = progress,
                    shouldTriggerAutoCapture = false,
                    qualityFlags = flags
                )
            }
        } else {
            stableSinceMs = 0L
            state = CaptureState.PAGE_DETECTED
            return CaptureUiSnapshot(
                state = state,
                guidance = "Page detected — hold steady",
                smoothedQuad = smoothed,
                gutter = result.gutter,
                stabilityProgress = 0f,
                shouldTriggerAutoCapture = false,
                qualityFlags = flags
            )
        }
    }
}
