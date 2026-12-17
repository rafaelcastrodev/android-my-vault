package dev.myvault

import android.os.Process
import androidx.annotation.StringRes
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.room3.useReaderConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.core.security.Pin
import dev.myvault.core.security.PinAttemptLimiter
import dev.myvault.core.security.VaultKeyManager
import dev.myvault.core.session.CreateResult
import dev.myvault.core.session.GateState
import dev.myvault.feature.lock.LockScreenTags
import dev.myvault.feature.setup.SetupTags
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.typePin
import dev.myvault.testing.waitForTag
import dev.myvault.testing.waitForText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

/** M4 acceptance on the device: first access, lock, wrong and right PIN, database open (ADR 0009). */
@RunWith(AndroidJUnit4::class)
class VaultUnlockFlowTest {
    private val vault = VaultTestRule(VaultTestRule.Initial.EMPTY)
    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(vault).around(composeRule)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun string(
        @StringRes id: Int,
    ): String = composeRule.activity.getString(id)

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).let { descriptor ->
            android.os.ParcelFileDescriptor
                .AutoCloseInputStream(descriptor)
                .use { String(it.readBytes()) }
        }

    private fun databaseTableCount(): Long {
        val handle = checkNotNull(vault.container.session.databaseOrNull())
        return runBlocking {
            handle.database.useReaderConnection { connection ->
                connection.usePrepared("SELECT count(*) FROM sqlite_master WHERE type = 'table'") { statement ->
                    check(statement.step())
                    statement.getLong(0)
                }
            }
        }
    }

    @Test
    fun createLockWrongPinRightPinOpensTheDatabase() {
        shell("logcat -c")
        // Warning → PIN → confirmation → creation (~3 s) → biometric offer (when the device has one).
        composeRule.waitForTag(SetupTags.WARNING, timeoutMs = 5_000)
        composeRule.onNodeWithTag(SetupTags.ACCEPT_WARNING).performClick()
        composeRule.onNodeWithTag(SetupTags.CREATE_PIN).assertIsDisplayed()
        composeRule.typePin(VaultTestRule.PIN)
        composeRule.onNodeWithTag(SetupTags.CONFIRM_PIN).assertIsDisplayed()
        composeRule.typePin(VaultTestRule.PIN)
        composeRule.onNodeWithTag(SetupTags.CREATING).assertIsDisplayed()

        composeRule.waitUntil(VaultTestRule.UNLOCK_TIMEOUT_MS) {
            composeRule.onAllNodes(hasTestTag(SetupTags.OFFER_BIOMETRICS)).fetchSemanticsNodes().isNotEmpty() ||
                composeRule.onAllNodes(hasText(string(R.string.gallery_title))).fetchSemanticsNodes().isNotEmpty()
        }
        if (composeRule.onAllNodes(hasTestTag(SetupTags.OFFER_BIOMETRICS)).fetchSemanticsNodes().isNotEmpty()) {
            assertTrue(vault.container.session.isUnlocked.value)
            composeRule.onNodeWithTag(SetupTags.SKIP_BIOMETRICS).performClick()
        }
        composeRule.waitForText(string(R.string.gallery_title))
        assertEquals(GateState.UNLOCKED, vault.container.vaultAccess.gateState.value)
        assertTrue(databaseTableCount() > 0)

        // Lock from the gallery: keys wiped, database closed.
        composeRule.onNodeWithContentDescription(string(R.string.action_lock)).performClick()
        composeRule.waitForTag(LockScreenTags.ROOT)
        assertFalse(vault.container.session.isUnlocked.value)
        assertNull(vault.container.session.databaseOrNull())

        // Wrong PIN: generic message, still locked, one failure persisted.
        composeRule.typePin(VaultTestRule.WRONG_PIN)
        composeRule.waitForText(string(R.string.lock_wrong_pin))
        composeRule.onNodeWithText(string(R.string.gallery_title)).assertDoesNotExist()
        assertFalse(vault.container.session.isUnlocked.value)
        val keys = File(VaultTestRule.vaultDirectory(), "keys")
        assertTrue(File(keys, PinAttemptLimiter.FILE_NAME).isFile)

        // Right PIN: unlocked and the database opens with the key from the slot.
        composeRule.typePin(VaultTestRule.PIN)
        composeRule.waitForText(string(R.string.gallery_title))
        assertTrue(vault.container.session.isUnlocked.value)
        assertTrue(databaseTableCount() > 0)
        assertEquals(0L, runBlocking { vault.container.vaultAccess.remainingPinLockoutMs() })
        assertTrue(File(keys, VaultKeyManager.PIN_SLOT_FILE_NAME).isFile)

        // The PINs never reach the log.
        val log = shell("logcat -d -v raw --pid=${Process.myPid()}")
        assertFalse("PIN found in logcat", log.contains(VaultTestRule.PIN))
        assertFalse("PIN found in logcat", log.contains(VaultTestRule.WRONG_PIN))
    }

    @Test
    fun goingToTheBackgroundLocksAndReturnsToTheLockScreen() {
        runBlocking {
            val created = vault.container.vaultAccess.createVault(Pin.of(VaultTestRule.PIN.toCharArray()))
            check(created == CreateResult.Created)
        }
        vault.container.vaultAccess.finishSetup()
        composeRule.waitForText(string(R.string.gallery_title))
        assertTrue(vault.container.session.isUnlocked.value)

        // onStop (not a configuration change) locks immediately (D2).
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertFalse(vault.container.session.isUnlocked.value)
        assertNull(vault.container.session.databaseOrNull())
        assertEquals(GateState.LOCKED, vault.container.vaultAccess.gateState.value)

        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.waitForTag(LockScreenTags.ROOT)
        composeRule.onNodeWithText(string(R.string.gallery_title)).assertDoesNotExist()

        composeRule.typePin(VaultTestRule.PIN)
        composeRule.waitForText(string(R.string.gallery_title))
    }
}
