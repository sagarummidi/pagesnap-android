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
    val stabilityWindowMs: Long = 1000L,
    val cooldownMs: Long = 1400L,
    val maxCornerDelta: Float = 0.045f,
    val maxStableFrameHamming: Int = 5,
    val minBrightness: Float = 20f,
    val minSharpnessVar: Float = 12f,
    val minPageTurnHamming: Int = 14,
    val requiredPageTurnFrames: Int = 3,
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
 * Deterministic, thread-safe state machine for direct 1-second hold-to-capture
 * with zero nagging distance/framing blockers and strict anti-double-capture protection.
 */
class CaptureController(
    private var config: CaptureConfig = CaptureConfig()
) {
    private val smoother = QuadSmoother()
    private var state: CaptureState = CaptureState.SEARCHING
    private var lastSmoothedQuad: PageQuad? = null
    private var lastFrameHash: Long? = null
    private var stableSinceMs: Long = 0L
    private var jitterGraceUsed: Boolean = false
    private var cooldownUntilMs: Long = 0L
    private var lastCapturedHash: Long? = null
    private var consecutiveDifferentFrames: Int = 0

    @Synchronized
    fun updateConfig(newConfig: CaptureConfig) {
        config = newConfig
    }

    @Synchronized
    fun currentQuad(): PageQuad? = lastSmoothedQuad

    @Synchronized
    fun onCameraError(): CaptureUiSnapshot {
        state = CaptureState.CAMERA_ERROR
        smoother.reset()
        lastSmoothedQuad = null
        lastFrameHash = null
        stableSinceMs = 0L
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

    @Synchronized
    fun onCaptureStarted() {
        state = CaptureState.CAPTURING
        stableSinceMs = 0L
        jitterGraceUsed = false
    }

    @Synchronized
    fun onCaptureCompleted(capturedHash: Long?, nowMs: Long) {
        state = CaptureState.WAITING_FOR_NEXT_PAGE
        if (capturedHash != null) {
            lastCapturedHash = capturedHash
        }
        cooldownUntilMs = nowMs + config.cooldownMs
        stableSinceMs = 0L
        jitterGraceUsed = false
        consecutiveDifferentFrames = 0
    }

    @Synchronized
    fun onCaptureFailed(nowMs: Long) {
        state = CaptureState.SEARCHING
        cooldownUntilMs = nowMs + 500L
        stableSinceMs = 0L
        jitterGraceUsed = false
    }

    @Synchronized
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
        val prevHash = lastFrameHash
        val smoothed = smoother.update(result.quad)
        lastSmoothedQuad = smoothed
        lastFrameHash = result.dHash

        val flags = mutableSetOf<QualityFlag>()
        if (result.quality.meanBrightness < config.minBrightness) flags += QualityFlag.LOW_LIGHT
        if (result.quality.sharpnessLaplacianVar < config.minSharpnessVar) flags += QualityFlag.BLURRY

        // 1. Post-capture cooldown & strict anti-double-capture gate.
        // Requires cooldown elapsed AND multiple consecutive frames with a genuinely different scene.
        if (state == CaptureState.CAPTURED || state == CaptureState.WAITING_FOR_NEXT_PAGE) {
            state = CaptureState.WAITING_FOR_NEXT_PAGE
            val diffEnough = lastCapturedHash == null ||
                PerceptualHash.hammingDistance(lastCapturedHash!!, result.dHash) >= config.minPageTurnHamming

            if (diffEnough) {
                consecutiveDifferentFrames++
            } else {
                consecutiveDifferentFrames = 0
            }

            if (nowMs >= cooldownUntilMs && consecutiveDifferentFrames >= config.requiredPageTurnFrames) {
                state = CaptureState.SEARCHING
                consecutiveDifferentFrames = 0
                stableSinceMs = 0L
                jitterGraceUsed = false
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

        // 2. Only block on pitch-dark / covered lens (never nag about distance, clipping, or slight blur)
        if (result.quality.meanBrightness < config.minBrightness) {
            state = CaptureState.LOW_LIGHT
            stableSinceMs = 0L
            jitterGraceUsed = false
            return CaptureUiSnapshot(
                state = state,
                guidance = "Too dark — turn on flash or move to brighter light",
                smoothedQuad = smoothed,
                gutter = result.gutter,
                stabilityProgress = 0f,
                shouldTriggerAutoCapture = false,
                qualityFlags = flags
            )
        }

        // 3. Even after unlocking, refuse to auto-capture the exact same page again
        if (lastCapturedHash != null &&
            PerceptualHash.hammingDistance(lastCapturedHash!!, result.dHash) < config.minPageTurnHamming
        ) {
            state = CaptureState.WAITING_FOR_NEXT_PAGE
            stableSinceMs = 0L
            jitterGraceUsed = false
            return CaptureUiSnapshot(
                state = state,
                guidance = "Already captured — move to next page",
                smoothedQuad = smoothed,
                gutter = result.gutter,
                stabilityProgress = 0f,
                shouldTriggerAutoCapture = false,
                qualityFlags = flags
            )
        }

        if (!config.autoCaptureEnabled) {
            state = if (smoothed != null) CaptureState.PAGE_DETECTED else CaptureState.SEARCHING
            stableSinceMs = 0L
            return CaptureUiSnapshot(
                state = state,
                guidance = "Tap shutter to capture",
                smoothedQuad = smoothed,
                gutter = result.gutter,
                stabilityProgress = 0f,
                shouldTriggerAutoCapture = false,
                qualityFlags = flags
            )
        }

        // 4. Direct 1-second hold-to-capture stability check.
        // Works whether a page outline is detected OR the page fills the whole camera frame.
        if (prevHash == null) {
            stableSinceMs = nowMs
            jitterGraceUsed = false
            state = CaptureState.PAGE_DETECTED
            return CaptureUiSnapshot(
                state = state,
                guidance = "Hold steady (1s) to capture",
                smoothedQuad = smoothed,
                gutter = result.gutter,
                stabilityProgress = 0f,
                shouldTriggerAutoCapture = false,
                qualityFlags = flags
            )
        }

        val visualDiff = PerceptualHash.hammingDistance(prevHash, result.dHash)
        val quadMoveOk = if (prevQuad != null && smoothed != null) {
            prevQuad.averageCornerDelta(smoothed) <= config.maxCornerDelta
        } else {
            true
        }
        val frameIsSteady = visualDiff <= config.maxStableFrameHamming && quadMoveOk

        if (frameIsSteady) {
            jitterGraceUsed = false
            if (stableSinceMs == 0L) {
                stableSinceMs = nowMs
            }
            val elapsed = nowMs - stableSinceMs
            val progress = (elapsed.toFloat() / config.stabilityWindowMs.coerceAtLeast(1L)).coerceIn(0f, 1f)

            return if (progress >= 1f) {
                // Immediately lock into CAPTURING synchronously so a second analysis frame
                // cannot race and trigger a duplicate capture before takePicture() starts.
                state = CaptureState.CAPTURING
                stableSinceMs = 0L
                jitterGraceUsed = false
                CaptureUiSnapshot(
                    state = CaptureState.READY,
                    guidance = "Capturing...",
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
        } else if (!jitterGraceUsed && stableSinceMs > 0L && visualDiff <= config.maxStableFrameHamming + 3) {
            // 1-frame grace against micro hand tremor so the 1s hold feels smooth and responsive
            jitterGraceUsed = true
            val elapsed = nowMs - stableSinceMs
            val progress = (elapsed.toFloat() / config.stabilityWindowMs.coerceAtLeast(1L)).coerceIn(0f, 0.95f)
            state = CaptureState.STABILIZING
            return CaptureUiSnapshot(
                state = CaptureState.STABILIZING,
                guidance = "Hold steady...",
                smoothedQuad = smoothed,
                gutter = result.gutter,
                stabilityProgress = progress,
                shouldTriggerAutoCapture = false,
                qualityFlags = flags
            )
        } else {
            stableSinceMs = nowMs
            jitterGraceUsed = false
            state = CaptureState.PAGE_DETECTED
            return CaptureUiSnapshot(
                state = state,
                guidance = "Hold steady (1s) to capture",
                smoothedQuad = smoothed,
                gutter = result.gutter,
                stabilityProgress = 0f,
                shouldTriggerAutoCapture = false,
                qualityFlags = flags
            )
        }
    }
}
