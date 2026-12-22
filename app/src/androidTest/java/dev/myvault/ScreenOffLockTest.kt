package dev.myvault

import android.app.KeyguardManager
import androidx.annotation.StringRes
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.domain.model.AutoLockTimeout
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.waitForText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Screen off always locks (ADR 0019, D1), with the real `KEYCODE_SLEEP`:
 * during the grace period in the background (screen-off broadcast) and in
 * the foreground (`onStop` with the screen already off). The device may stay
 * at its own lock screen afterwards.
 *
 * Opt-in (`-e vaultScreenOff on`), one method per run: on a device with a
 * secure lock screen the sleep key locks the device, and until a person
 * unlocks it neither the activity nor the Keystore keys
 * (`setUnlockedDeviceRequired`) are usable. Run each method alone, after the
 * suite, unlocking the device in between:
 *
 * ```
 * adb shell am instrument -w -e class dev.myvault.ScreenOffLockTest#sleepKeyInTheForegroundLocks \
 *   -e vaultScreenOff on dev.myvault.test/androidx.test.runner.AndroidJUnitRunner
 * ```
 *
 * The instrumented process is never frozen by the system, so this does not
 * cover a broadcast delayed to a frozen process (see ADR 0019).
 */
@RunWith(AndroidJUnit4::class)
class ScreenOffLockTest {
    private val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(vault).around(compose)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun string(
        @StringRes id: Int,
    ): String = compose.activity.getString(id)

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).let { descriptor ->
            android.os.ParcelFileDescriptor
                .AutoCloseInputStream(descriptor)
                .use { String(it.readBytes()) }
        }

    private fun waitFor(
        timeoutMs: Long,
        condition: () -> Boolean,
    ) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "condition not met in $timeoutMs ms" }
            Thread.sleep(50)
        }
    }

    private fun openWithGracePeriod() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("vaultScreenOff") == "on")
        val keyguard = compose.activity.getSystemService(KeyguardManager::class.java)
        assumeFalse("device locked: unlock it before this test", keyguard.isDeviceLocked)
        compose.waitForText(string(R.string.gallery_title))
        assertTrue(runBlocking { vault.container.preferences.setAutoLock(AutoLockTimeout.MINUTES_5) })
    }

    /** In the foreground the activity stops with the screen already off and locks at once. */
    @Test
    fun sleepKeyInTheForegroundLocks() {
        openWithGracePeriod()
        val session = vault.container.session
        shell("input keyevent KEYCODE_SLEEP")
        waitFor(5_000) { !session.isUnlocked.value }
        assertNull(vault.container.autoLock.pendingDeadline)
        shell("input keyevent KEYCODE_WAKEUP")
    }

    /** In the background, during a 5 min grace period, the screen-off broadcast locks. */
    @Test
    fun sleepKeyInTheBackgroundLocksDuringTheGracePeriod() {
        openWithGracePeriod()
        val session = vault.container.session
        shell("input keyevent KEYCODE_HOME")
        waitFor(5_000) { vault.container.autoLock.pendingDeadline != null }
        assertTrue(session.isUnlocked.value)
        shell("input keyevent KEYCODE_SLEEP")
        waitFor(5_000) { !session.isUnlocked.value }
        assertNull(vault.container.autoLock.pendingDeadline)
        shell("input keyevent KEYCODE_WAKEUP")
    }
}
