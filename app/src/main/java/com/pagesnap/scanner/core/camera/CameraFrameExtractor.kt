package com.pagesnap.scanner.core.camera

import androidx.camera.core.ImageProxy
import com.pagesnap.scanner.core.vision.YFrame
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Extracts a downscaled, rotation-normalized Y-plane frame directly from CameraX ImageProxy.
 * Reuses its output ByteArray to eliminate per-frame allocations on the analysis thread.
 */
class CameraFrameExtractor(
    private val maxLongSide: Int = 180
) {
    private var reusableLuma = ByteArray(0)

    fun extractUprightYFrame(imageProxy: ImageProxy): YFrame {
        val srcW = imageProxy.width
        val srcH = imageProxy.height
        val rotation = ((imageProxy.imageInfo.rotationDegrees % 360) + 360) % 360
        val plane = imageProxy.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride

        val scale = maxLongSide.toFloat() / max(srcW, srcH).toFloat()
        val sampleW = max(24, (srcW * scale).roundToInt())
        val sampleH = max(24, (srcH * scale).roundToInt())

        val swap = rotation == 90 || rotation == 270
        val outW = if (swap) sampleH else sampleW
        val outH = if (swap) sampleW else sampleH
        val outSize = outW * outH

        if (reusableLuma.size < outSize) {
            reusableLuma = ByteArray(outSize)
        }

        val xStep = srcW.toFloat() / sampleW.toFloat()
        val yStep = srcH.toFloat() / sampleH.toFloat()
        val limit = buffer.limit()

        for (sy in 0 until sampleH) {
            val srcY = (sy * yStep).toInt().coerceIn(0, srcH - 1)
            val rowBase = srcY * rowStride
            for (sx in 0 until sampleW) {
                val srcX = (sx * xStep).toInt().coerceIn(0, srcW - 1)
                val idx = rowBase + srcX * pixelStride
                val yByte = if (idx in 0 until limit) buffer.get(idx) else 0

                val dstX: Int
                val dstY: Int
                when (rotation) {
                    90 -> {
                        dstX = sampleH - 1 - sy
                        dstY = sx
                    }
                    180 -> {
                        dstX = sampleW - 1 - sx
                        dstY = sampleH - 1 - sy
                    }
                    270 -> {
                        dstX = sy
                        dstY = sampleW - 1 - sx
                    }
                    else -> {
                        dstX = sx
                        dstY = sy
                    }
                }
                reusableLuma[dstY * outW + dstX] = yByte
            }
        }

        return YFrame(width = outW, height = outH, luma = reusableLuma)
    }
}
