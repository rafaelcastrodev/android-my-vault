package dev.myvault.data.viewer

import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

/** ADR 0015 D1: output pixels only; decoder and GPU allocations are additional. */
class PhotoBudget(
    memoryClassMiB: Int,
) {
    val bytes: Long = min(memoryClassMiB.coerceAtLeast(1).toLong() * 1024 * 1024 / 10, 32L * 1024 * 1024)

    fun size(
        width: Int,
        height: Int,
    ): Pair<Int, Int> {
        require(width > 0 && height > 0)
        val pixels = bytes / 4
        val scale = min(1.0, min(4096.0 / maxOf(width, height), sqrt(pixels.toDouble() / width / height)))
        return floor(width * scale).toInt().coerceAtLeast(1) to floor(height * scale).toInt().coerceAtLeast(1)
    }
}
