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
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.app.navigation.TopLevelDestination
import dev.myvault.app.navigation.VaultNavTags
import dev.myvault.core.designsystem.component.PinInputDefaults
import dev.myvault.core.designsystem.component.PinInputTags
import dev.myvault.core.designsystem.component.StatusStateTags
import dev.myvault.feature.lock.LockScreenTags
import dev.myvault.feature.settings.SettingsTags
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppNavigationTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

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
        typeDigits(PinInputDefaults.PIN_LENGTH)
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
        typeDigits(PinInputDefaults.PIN_LENGTH - 1)
        composeRule.onNodeWithTag(PinInputTags.BACKSPACE).performClick()
        typeDigits(1)
        composeRule.onNodeWithTag(LockScreenTags.ROOT).assertIsDisplayed()
        typeDigits(1)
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
