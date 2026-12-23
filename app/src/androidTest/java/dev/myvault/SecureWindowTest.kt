package dev.myvault

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.ParcelFileDescriptor
import android.view.WindowManager
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.feature.lock.LockScreenTags
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.waitForTag
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * FLAG_SECURE (ADR 0009, D1): the window is marked secure and a shell
 * `screencap` of the lock screen is black. Android 11 refuses the capture
 * instead and returns no image (ADR 0023). Control: with the flag cleared for
 * a moment, the same capture shows the keypad.
 */
@RunWith(AndroidJUnit4::class)
class SecureWindowTest {
    private val vault = VaultTestRule(VaultTestRule.Initial.LOCKED)
    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(vault).around(composeRule)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun screencapBytes(): ByteArray =
        ParcelFileDescriptor
            .AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("screencap -p"))
            .use { it.readBytes() }

    private fun decode(bytes: ByteArray): Bitmap =
        checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "screencap returned no image" }

    /** Fraction of non-black pixels in the middle of the screen (away from system bars). */
    private fun nonBlackFraction(bitmap: Bitmap): Double {
        var nonBlack = 0
        var total = 0
        val xs = (bitmap.width / 10) until (bitmap.width * 9 / 10) step 4
        val ys = (bitmap.height / 5) until (bitmap.height * 4 / 5) step 4
        for (y in ys) {
            for (x in xs) {
                val pixel = bitmap.getPixel(x, y)
                val brightest = maxOf((pixel shr 16) and 0xFF, (pixel shr 8) and 0xFF, pixel and 0xFF)
                if (brightest > 4) nonBlack++
                total++
            }
        }
        return nonBlack.toDouble() / total
    }

    private fun settle() {
        composeRule.waitForIdle()
        Thread.sleep(SETTLE_MS)
    }

    @Test
    fun windowIsSecure() {
        composeRule.activityRule.scenario.onActivity { activity ->
            assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        }
    }

    @Test
    fun screencapOfTheLockScreenIsBlack() {
        composeRule.waitForTag(LockScreenTags.ROOT, timeoutMs = 5_000)
        settle()
        val capture = screencapBytes()
        val refused = Build.VERSION.SDK_INT < Build.VERSION_CODES.S && capture.isEmpty()
        val secure = if (refused) 0.0 else nonBlackFraction(decode(capture))

        composeRule.activityRule.scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        settle()
        val control =
            try {
                nonBlackFraction(decode(screencapBytes()))
            } finally {
                composeRule.activityRule.scenario.onActivity {
                    it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

        assertTrue("secure capture shows content: $secure", secure < 0.001)
        assertTrue("control capture is black too: $control", control > 0.05)
    }

    private companion object {
        const val SETTLE_MS = 1_000L
    }
}
