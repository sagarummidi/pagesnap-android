package com.pagesnap.scanner.core.vision

/**
 * Area-averaged 64-bit difference hash (dHash) computed directly on a downscaled Y-plane buffer.
 * Averaging each 8x9 grid cell makes the hash robust to hand tremor, camera sensor noise,
 * and slight focus/exposure shifts so the same page is never double-captured, while genuine
 * page turns produce a large Hamming distance.
 */
object PerceptualHash {
    fun computeDHash(luma: ByteArray, width: Int, height: Int): Long {
        if (width < 9 || height < 8 || luma.size < width * height) return 0L
        val grid = IntArray(8 * 9)
        for (row in 0 until 8) {
            val y0 = (row * height) / 8
            val y1 = (((row + 1) * height) / 8).coerceAtLeast(y0 + 1).coerceAtMost(height)
            for (col in 0 until 9) {
                val x0 = (col * width) / 9
                val x1 = (((col + 1) * width) / 9).coerceAtLeast(x0 + 1).coerceAtMost(width)
                var sum = 0
                var count = 0
                for (y in y0 until y1) {
                    val rowOffset = y * width
                    for (x in x0 until x1) {
                        sum += luma[rowOffset + x].toInt() and 0xFF
                        count++
                    }
                }
                grid[row * 9 + col] = if (count > 0) sum / count else 0
            }
        }

        var hash = 0L
        var bit = 0
        for (row in 0 until 8) {
            val base = row * 9
            for (col in 0 until 8) {
                if (grid[base + col] > grid[base + col + 1]) {
                    hash = hash or (1L shl bit)
                }
                bit++
            }
        }
        return hash
    }

    fun hammingDistance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)
}
