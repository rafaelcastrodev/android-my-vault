package dev.myvault

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.app.navigation.TopLevelDestination
import dev.myvault.app.navigation.VaultNavTags
import dev.myvault.feature.lock.LockScreenTags
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivityLaunchTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun launchesLockedWithoutVaultContent() {
        composeRule.onNodeWithTag(LockScreenTags.ROOT).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.lock_prompt)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.gallery_title)).assertDoesNotExist()
        TopLevelDestination.entries.forEach { destination ->
            composeRule.onNodeWithTag(VaultNavTags.item(destination)).assertDoesNotExist()
        }
    }
}
