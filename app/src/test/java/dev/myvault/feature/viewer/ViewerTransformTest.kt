package dev.myvault.feature.viewer

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerTransformTest {
    @Test
    fun zoomAndPanAreBoundedByTheFittedImage() {
        val enlarged = ViewerTransform().update(99f, 9999f, -9999f, 0f, 0f, 1000f, 1000f, 2000, 1000)
        assertEquals(5f, enlarged.scale)
        assertEquals(2000f, enlarged.x)
        assertEquals(-750f, enlarged.y)
        assertEquals(ViewerTransform(), enlarged.update(0.01f, 0f, 0f, 0f, 0f, 1000f, 1000f, 2000, 1000))
    }

    @Test
    fun pinchKeepsItsFocalPointAndLetterboxDoesNotPan() {
        val zoom = ViewerTransform().update(2f, 0f, 0f, 100f, 0f, 1000f, 1000f, 2000, 1000)
        assertEquals(-100f, zoom.x)
        assertEquals(0f, zoom.y)
    }

    @Test
    fun swipesNavigateOnlyAtFitAndWithoutMultitouch() {
        fun direction(
            x: Float,
            y: Float = 0f,
            zoomed: Boolean = false,
            pinch: Boolean = false,
        ): Int = ViewerSwipe(64f, zoomed).apply { add(x, y, pinch) }.direction()
        assertEquals(1, direction(-100f))
        assertEquals(-1, direction(100f))
        assertEquals(0, direction(63f))
        assertEquals(0, direction(100f, 100f))
        assertEquals(0, direction(-1000f, zoomed = true))
        assertEquals(0, direction(-1000f, pinch = true))
    }
}
