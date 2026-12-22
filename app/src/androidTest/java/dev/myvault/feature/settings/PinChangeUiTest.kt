package dev.myvault.feature.settings

import android.os.Process
import androidx.annotation.StringRes
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.MainActivity
import dev.myvault.R
import dev.myvault.app.navigation.TopLevelDestination
import dev.myvault.app.navigation.VaultNavTags
import dev.myvault.core.security.BiometricSlotManager
import dev.myvault.core.security.Pin
import dev.myvault.core.security.VaultKeyException
import dev.myvault.core.security.VaultKeyManager
import dev.myvault.feature.lock.LockScreenTags
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.typePin
import dev.myvault.testing.waitForTag
import dev.myvault.testing.waitForText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom

/**
 * PIN change through Settings on the device (ADR 0019, D3): current PIN, a
 * refused identical PIN, new PIN, confirmation and the ~6 s re-seal; then the
 * old PIN fails and the new one unlocks. The biometric slot file is kept
 * byte for byte (a real slot needs a fingerprint; a placeholder stands in).
 */
@RunWith(AndroidJUnit4::class)
class PinChangeUiTest {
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

    private fun opens(digits: String): Boolean {
        val manager =
            VaultKeyManager(
                File(VaultTestRule.vaultDirectory(), "keys"),
                dev.myvault.core.security
                    .KeystoreSlotKeyStore(),
            )
        return try {
            runBlocking { manager.unlock(Pin.of(digits.toCharArray())).close() }
            true
        } catch (_: VaultKeyException.InvalidPin) {
            false
        }
    }

    @Test
    fun changesThePinOldFailsNewUnlocksBiometricSlotKept() {
        shell("logcat -c")
        val keys = File(VaultTestRule.vaultDirectory(), "keys")
        val bioSlot =
            File(keys, BiometricSlotManager.BIO_SLOT_FILE_NAME).apply {
                writeBytes("MVKB".toByteArray() + ByteArray(60).also(SecureRandom()::nextBytes))
            }
        val bioBytes = bioSlot.readBytes()

        compose.waitForText(string(R.string.gallery_title))
        compose.onNodeWithTag(VaultNavTags.item(TopLevelDestination.SETTINGS)).performClick()
        compose.waitForTag(SettingsTags.CHANGE_PIN)
        compose.onNodeWithTag(SettingsTags.CHANGE_PIN).performClick()
        compose.waitForTag(SettingsTags.PIN_CHANGE)

        compose.typePin(VaultTestRule.PIN)
        compose.waitForText(string(R.string.settings_pin_change_new))
        // Same as the current PIN: refused at once.
        compose.typePin(VaultTestRule.PIN)
        compose.waitForText(string(R.string.settings_pin_change_same))
        compose.typePin(NEW_PIN)
        compose.waitForText(string(R.string.settings_pin_change_confirm))
        compose.typePin(NEW_PIN)
        compose.waitForTag(SettingsTags.PIN_CHANGE_PROGRESS, timeoutMs = 5_000)
        compose.waitForText(string(R.string.settings_pin_changed), timeoutMs = 30_000)

        assertArrayEquals(bioBytes, bioSlot.readBytes())
        assertFalse(opens(VaultTestRule.PIN))
        assertTrue(opens(NEW_PIN))
        // The placeholder would be removed by the lock screen (no K_bio behind it).
        bioSlot.delete()

        compose.onNodeWithTag(SettingsTags.LIST).performScrollToNode(hasTestTag(SettingsTags.LOCK_NOW))
        compose.onNodeWithTag(SettingsTags.LOCK_NOW).performClick()
        compose.waitForTag(LockScreenTags.ROOT)
        compose.typePin(VaultTestRule.PIN)
        compose.waitForText(string(R.string.lock_wrong_pin))
        compose.onNodeWithText(string(R.string.gallery_title)).assertDoesNotExist()
        compose.typePin(NEW_PIN)
        compose.waitForText(string(R.string.gallery_title))

        val log = shell("logcat -d -v raw --pid=${Process.myPid()}")
        assertFalse("PIN found in logcat", log.contains(VaultTestRule.PIN))
        assertFalse("PIN found in logcat", log.contains(NEW_PIN))
    }

    private companion object {
        const val NEW_PIN = "476190"
    }
}
