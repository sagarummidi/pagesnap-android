package com.pagesnap.scanner.core.common

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.File
import kotlin.math.max

/**
 * Shared EXIF-aware bounded bitmap decoder so every screen, thumbnail, OCR pass,
 * and PDF/DOCX exporter always sees upright pixels without OOM risk.
 */
object ExifBitmapDecoder {

    fun decodeUprightBounded(
        file: File,
        maxLongSide: Int = 2048,
        extraRotationDegrees: Int = 0,
        preferredConfig: Bitmap.Config = Bitmap.Config.ARGB_8888
    ): Bitmap? {
        if (!file.exists() || file.length() == 0L) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val maxDim = max(bounds.outWidth, bounds.outHeight)
        if (maxDim <= 0) return null

        var sample = 1
        while (maxDim / (sample * 2) >= maxLongSide) {
            sample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = preferredConfig
        }
        val raw = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null

        val exifDeg = readExifRotationDegrees(file)
        val totalRotation = ((exifDeg + extraRotationDegrees) % 360 + 360) % 360
        if (totalRotation == 0) return raw

        val rotated = rotateBitmapExact(raw, totalRotation)
        if (rotated !== raw) raw.recycle()
        return rotated
    }

    /**
     * Exact lossless pixel-buffer rotation for 90 / 180 / 270 degrees
     * (fast, crisp, zero bilinear blur, works identically on device and JVM tests).
     */
    fun rotateBitmapExact(src: Bitmap, degrees: Int): Bitmap {
        val norm = ((degrees % 360) + 360) % 360
        if (norm == 0) return src
        if (norm != 90 && norm != 180 && norm != 270) {
            val matrix = Matrix().apply { postRotate(norm.toFloat()) }
            return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        }
        val w = src.width
        val h = src.height
        val srcPixels = IntArray(w * h)
        src.getPixels(srcPixels, 0, w, 0, 0, w, h)

        val dstW = if (norm == 180) w else h
        val dstH = if (norm == 180) h else w
        val dstPixels = IntArray(dstW * dstH)

        when (norm) {
            90 -> {
                for (y in 0 until h) {
                    val srcRow = y * w
                    val dstX = h - 1 - y
                    for (x in 0 until w) {
                        dstPixels[x * dstW + dstX] = srcPixels[srcRow + x]
                    }
                }
            }
            180 -> {
                val total = w * h
                for (i in 0 until total) {
                    dstPixels[total - 1 - i] = srcPixels[i]
                }
            }
            270 -> {
                for (y in 0 until h) {
                    val srcRow = y * w
                    for (x in 0 until w) {
                        val dstY = w - 1 - x
                        dstPixels[dstY * dstW + y] = srcPixels[srcRow + x]
                    }
                }
            }
        }

        val out = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        out.setPixels(dstPixels, 0, dstW, 0, 0, dstW, dstH)
        return out
    }

    fun readExifRotationDegrees(file: File): Int = runCatching {
        when (ExifInterface(file.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    }.getOrDefault(0)
}
