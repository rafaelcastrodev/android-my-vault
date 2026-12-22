package dev.myvault.feature.viewer

import kotlin.math.abs
import kotlin.math.min

/** Geometry independent of rendering, in viewport pixels. */
data class ViewerTransform(
    val scale: Float = 1f,
    val x: Float = 0f,
    val y: Float = 0f,
) {
    fun update(
        zoom: Float,
        panX: Float,
        panY: Float,
        centerX: Float,
        centerY: Float,
        width: Float,
        height: Float,
        imageWidth: Int,
        imageHeight: Int,
    ): ViewerTransform {
        if (width <= 0 || height <= 0) return ViewerTransform()
        val nextScale = (scale * zoom).coerceIn(1f, 5f)
        if (nextScale == 1f) return ViewerTransform()
        val ratio = nextScale / scale
        val fit = min(width / imageWidth, height / imageHeight)
        val limitX = ((imageWidth * fit * nextScale - width) / 2).coerceAtLeast(0f)
        val limitY = ((imageHeight * fit * nextScale - height) / 2).coerceAtLeast(0f)
        return ViewerTransform(
            nextScale,
            (x * ratio + centerX * (1 - ratio) + panX).coerceIn(-limitX, limitX),
            (y * ratio + centerY * (1 - ratio) + panY).coerceIn(-limitY, limitY),
        )
    }
}

/** One navigation at gesture end; pinching or starting zoomed always suppresses navigation. */
internal class ViewerSwipe(
    private val threshold: Float,
    zoomed: Boolean,
) {
    private var suppressed = zoomed
    private var x = 0f
    private var y = 0f

    fun add(
        dx: Float,
        dy: Float,
        multitouch: Boolean,
    ) {
        suppressed = suppressed || multitouch
        x += dx
        y += dy
    }

    /** Negative means previous; positive means next. */
    fun direction(): Int =
        when {
            suppressed || abs(x) < threshold || abs(x) < abs(y) * 1.5f -> 0
            x < 0 -> 1
            else -> -1
        }
}
