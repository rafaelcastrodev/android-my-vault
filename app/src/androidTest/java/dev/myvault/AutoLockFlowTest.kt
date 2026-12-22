package dev.myvault

import androidx.annotation.StringRes
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.core.session.GateState
import dev.myvault.domain.model.AutoLockTimeout
import dev.myvault.feature.lock.LockScreenTags
import dev.myvault.testing.TestBootClock
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.typePin
import dev.myvault.testing.waitForTag
import dev.myvault.testing.waitForText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** Grace period of the auto-lock through MainActivity's onStop/onStart (ADR 0019, D1), with a shifted clock. */
@RunWith(AndroidJUnit4::class)
class AutoLockFlowTest {
    private val clock = TestBootClock()
    private val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED, clock)
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(vault).around(compose)

    private fun string(
        @StringRes id: Int,
    ): String = compose.activity.getString(id)

    private fun background() = compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)

    private fun foreground() = compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)

    private fun setTimeout(timeout: AutoLockTimeout) {
        compose.waitForText(string(R.string.gallery_title))
        assertTrue(runBlocking { vault.container.preferences.setAutoLock(timeout) })
    }

    @Test
    fun returningWithinTheGracePeriodKeepsTheVaultOpen() {
        setTimeout(AutoLockTimeout.MINUTE_1)
        background()
        assertTrue(vault.container.session.isUnlocked.value)
        assertNotNull(vault.container.autoLock.pendingDeadline)
        clock.offsetMs += 50_000
        foreground()
        assertTrue(vault.container.session.isUnlocked.value)
        assertNull(vault.container.autoLock.pendingDeadline)
        compose.waitForText(string(R.string.gallery_title))
    }

    @Test
    fun returningAfterTheDeadlineShowsTheLockScreen() {
        setTimeout(AutoLockTimeout.SECONDS_30)
        background()
        assertTrue(vault.container.session.isUnlocked.value)
        clock.offsetMs += 31_000
        foreground()
        assertFalse(vault.container.session.isUnlocked.value)
        assertEquals(GateState.LOCKED, vault.container.vaultAccess.gateState.value)
        compose.waitForTag(LockScreenTags.ROOT)
        compose.onNodeWithText(string(R.string.gallery_title)).assertDoesNotExist()
        compose.typePin(VaultTestRule.PIN)
        compose.waitForText(string(R.string.gallery_title))
    }

    @Test
    fun anotherBootCountLocksOnReturn() {
        setTimeout(AutoLockTimeout.MINUTES_5)
        background()
        clock.boot = 2
        foreground()
        assertFalse(vault.container.session.isUnlocked.value)
        compose.waitForTag(LockScreenTags.ROOT)
    }

    @Test
    fun immediateIsTheDefaultAndLocksOnStop() {
        compose.waitForText(string(R.string.gallery_title))
        assertEquals(AutoLockTimeout.IMMEDIATE, vault.container.preferences.autoLock.value)
        background()
        assertFalse(vault.container.session.isUnlocked.value)
        assertNull(vault.container.autoLock.pendingDeadline)
    }
}
