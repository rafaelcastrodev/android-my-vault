package dev.myvault

import android.content.pm.ActivityInfo
import androidx.annotation.StringRes
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.app.navigation.TopLevelDestination
import dev.myvault.app.navigation.VaultNavTags
import dev.myvault.core.designsystem.component.PinInputDefaults
import dev.myvault.core.designsystem.component.PinInputTags
import dev.myvault.core.designsystem.component.StatusStateTags
import dev.myvault.feature.lock.LockScreenTags
import dev.myvault.feature.settings.LicensesTags
import dev.myvault.feature.settings.SettingsTags
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.typePin
import dev.myvault.testing.waitForTag
import dev.myvault.testing.waitForText
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** Navigation and lock gate with a real vault created before launch (locked: PIN ~3 s per unlock). */
@RunWith(AndroidJUnit4::class)
class AppNavigationTest {
    private val vault = VaultTestRule(VaultTestRule.Initial.LOCKED)
    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(vault).around(composeRule)

    @After
    fun restoreOrientation() {
        composeRule.activityRule.scenario.onActivity {
            it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun string(
        @StringRes id: Int,
    ): String = composeRule.activity.getString(id)

    private fun typeDigits(count: Int) {
        repeat(count) { composeRule.onNodeWithTag(PinInputTags.digit(it % 10)).performClick() }
    }

    private fun unlock() {
        composeRule.waitForTag(LockScreenTags.ROOT)
        composeRule.typePin(VaultTestRule.PIN)
        composeRule.waitForText(string(R.string.gallery_title))
        composeRule.onNodeWithText(string(R.string.gallery_title)).assertIsDisplayed()
    }

    private fun navItem(destination: TopLevelDestination) = composeRule.onNodeWithTag(VaultNavTags.item(destination))

    private fun pressBack() {
        composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
    }

    private fun assertLocked() {
        composeRule.onNodeWithTag(LockScreenTags.ROOT).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.gallery_title)).assertDoesNotExist()
        TopLevelDestination.entries.forEach { navItem(it).assertDoesNotExist() }
    }

    private fun rotateTo(orientation: Int) {
        composeRule.activityRule.scenario.onActivity { it.requestedOrientation = orientation }
        composeRule.waitForIdle()
    }

    @Test
    fun unlockOpensGalleryWithEmptyState() {
        unlock()
        navItem(TopLevelDestination.GALLERY).assertIsSelected()
        composeRule.onNodeWithTag(StatusStateTags.EMPTY).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.gallery_empty_title)).assertIsDisplayed()
    }

    @Test
    fun pinDotsReportOnlyTheDigitCount() {
        typeDigits(2)
        composeRule
            .onNodeWithTag(PinInputTags.DOTS)
            .assertContentDescriptionEquals(
                composeRule.activity.getString(R.string.pin_dots_description, 2, PinInputDefaults.PIN_LENGTH),
            )
    }

    @Test
    fun backspaceRemovesADigitBeforeUnlocking() {
        // "8026" ⌫ "1" leaves 4 digits; "13" then completes 802613.
        composeRule.typePin("8026")
        composeRule.onNodeWithTag(PinInputTags.BACKSPACE).performClick()
        composeRule.typePin("61")
        composeRule.onNodeWithTag(LockScreenTags.ROOT).assertIsDisplayed()
        composeRule.typePin("3")
        composeRule.waitForText(string(R.string.gallery_title))
        composeRule.onNodeWithText(string(R.string.gallery_title)).assertIsDisplayed()
    }

    @Test
    fun navigatesBetweenTopLevelDestinations() {
        unlock()

        navItem(TopLevelDestination.FOLDERS).performClick()
        navItem(TopLevelDestination.FOLDERS).assertIsSelected()
        composeRule.onNodeWithText(string(R.string.folders_empty_title)).assertIsDisplayed()

        navItem(TopLevelDestination.SETTINGS).performClick()
        navItem(TopLevelDestination.SETTINGS).assertIsSelected()
        composeRule.onNodeWithTag(SettingsTags.LOCK_NOW).assertIsDisplayed()

        navItem(TopLevelDestination.GALLERY).performClick()
        composeRule.onNodeWithText(string(R.string.gallery_title)).assertIsDisplayed()
    }

    @Test
    fun backFromTabReturnsToGallery() {
        unlock()
        navItem(TopLevelDestination.SETTINGS).performClick()
        composeRule.onNodeWithTag(SettingsTags.LOCK_NOW).assertIsDisplayed()

        pressBack()

        navItem(TopLevelDestination.GALLERY).assertIsSelected()
        composeRule.onNodeWithText(string(R.string.gallery_title)).assertIsDisplayed()
    }

    @Test
    fun lockFromSettingsDisposesContentAndReopensAtGallery() {
        unlock()
        navItem(TopLevelDestination.SETTINGS).performClick()

        composeRule.onNodeWithTag(SettingsTags.LOCK_NOW).performClick()
        assertLocked()

        unlock()
        navItem(TopLevelDestination.GALLERY).assertIsSelected()
        composeRule.onNodeWithTag(SettingsTags.LOCK_NOW).assertDoesNotExist()
    }

    /** M14: storage summary, version and the licenses screen, with back to Settings. */
    @Test
    fun settingsShowStorageVersionAndLicenses() {
        unlock()
        navItem(TopLevelDestination.SETTINGS).performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(hasTestTag(SettingsTags.STORAGE)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(SettingsTags.LIST).performScrollToNode(hasTestTag(SettingsTags.VERSION))
        composeRule.onNodeWithText(BuildConfig.VERSION_NAME, substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTags.LIST).performScrollToNode(hasTestTag(SettingsTags.LICENSES))
        composeRule.onNodeWithTag(SettingsTags.LICENSES).performClick()
        composeRule.waitForTag(LicensesTags.COMPONENTS)
        composeRule.onNodeWithText("net.zetetic:sqlcipher-android", substring = true).assertExists()
        navItem(TopLevelDestination.SETTINGS).assertIsSelected()
        composeRule.onNodeWithTag(SettingsTags.LIST).assertDoesNotExist()

        pressBack()
        composeRule.waitForTag(SettingsTags.LIST)
        navItem(TopLevelDestination.SETTINGS).assertIsSelected()
    }

    @Test
    fun lockFromGalleryTopBar() {
        unlock()
        composeRule.onNodeWithContentDescription(string(R.string.action_lock)).performClick()
        assertLocked()
    }

    @Test
    fun rotationKeepsDestinationWhileUnlocked() {
        unlock()
        navItem(TopLevelDestination.FOLDERS).performClick()

        rotateTo(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)

        composeRule.waitUntil(ROTATION_TIMEOUT_MS) {
            composeRule
                .onAllNodes(hasTestTag(VaultNavTags.item(TopLevelDestination.FOLDERS)))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        navItem(TopLevelDestination.FOLDERS).assertIsSelected()
        composeRule.onNodeWithText(string(R.string.folders_empty_title)).assertIsDisplayed()
        TopLevelDestination.entries.forEach { navItem(it).assertIsDisplayed() }
        // A configuration change is not a background transition (D2): still unlocked.
        assertTrue(vault.container.session.isUnlocked.value)
    }

    @Test
    fun rotationKeepsLockScreenAndLandscapeKeypadFits() {
        rotateTo(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)

        composeRule.waitUntil(ROTATION_TIMEOUT_MS) {
            composeRule.onAllNodes(hasTestTag(LockScreenTags.ROOT)).fetchSemanticsNodes().isNotEmpty()
        }
        assertLocked()
        (0..9).forEach { composeRule.onNodeWithTag(PinInputTags.digit(it)).assertIsDisplayed() }
        composeRule.onNodeWithTag(PinInputTags.BACKSPACE).assertIsDisplayed()
        unlock()
    }

    private companion object {
        const val ROTATION_TIMEOUT_MS = 5_000L
    }
}
