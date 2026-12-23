package dev.myvault

import android.os.Build
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.feature.lock.LockScreenTags
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.waitForTag
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * M14 posture on the device (ADR 0019): the backup manager refuses the app
 * (`bmgr backupnow`), and the activity window asks the system to hide
 * non-system overlays while it is visible (D6; Android 12+ only, ADR 0023).
 */
@RunWith(AndroidJUnit4::class)
class BackupAndOverlayTest {
    private val vault = VaultTestRule(VaultTestRule.Initial.LOCKED)
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(vault).around(compose)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).let { descriptor ->
            android.os.ParcelFileDescriptor
                .AutoCloseInputStream(descriptor)
                .use { String(it.readBytes()) }
        }

    @Test
    fun backupManagerRefusesTheApp() {
        val output = shell("bmgr backupnow ${instrumentation.targetContext.packageName}")
        assertTrue(output, output.contains("Backup is not allowed"))
    }

    @Test
    fun activityWindowHidesNonSystemOverlays() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        compose.waitForTag(LockScreenTags.ROOT, timeoutMs = 5_000)
        // The flag is private to the framework; the window manager's dump is the public evidence.
        val dump = shell("dumpsys window windows")
        val ours =
            dump
                .split("Window #")
                .filter { it.contains("${instrumentation.targetContext.packageName}/") }
        assertTrue("window not found", ours.isNotEmpty())
        assertTrue(ours.joinToString(), ours.any { it.contains("HIDE_NON_SYSTEM_OVERLAY_WINDOWS") })
    }
}
