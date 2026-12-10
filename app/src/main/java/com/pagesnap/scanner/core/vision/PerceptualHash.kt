package com.pagesnap.scanner.core.vision

/**
 * Lightweight 64-bit difference hash (dHash) computed directly on a downscaled Y-plane buffer.
 * Used to detect page turns and prevent duplicate captures without expensive full-res comparisons.
 */
object PerceptualHash {
    fun computeDHash(luma: ByteArray, width: Int, height: Int): Long {
        if (width < 9 || height < 8 || luma.size < width * height) return 0L
        var hash = 0L
        var bit = 0
        for (row in 0 until 8) {
            val y = ((row + 0.5f) * height / 8f).toInt().coerceIn(0, height - 1)
            val rowOffset = y * width
            for (col in 0 until 8) {
                val x1 = ((col + 0.5f) * width / 9f).toInt().coerceIn(0, width - 1)
                val x2 = ((col + 1.5f) * width / 9f).toInt().coerceIn(0, width - 1)
                val p1 = luma[rowOffset + x1].toInt() and 0xFF
                val p2 = luma[rowOffset + x2].toInt() and 0xFF
                if (p1 > p2) {
                    hash = hash or (1L shl bit)
                }
                bit++
            }
        }
        return hash
    }

    fun hammingDistance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)
}
