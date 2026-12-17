package dev.myvault

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.app.navigation.TopLevelDestination
import dev.myvault.app.navigation.VaultNavTags
import dev.myvault.feature.lock.LockScreenTags
import dev.myvault.feature.setup.SetupTags
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.waitForTag
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** D6: the first access appears only without slot and database. */
@RunWith(AndroidJUnit4::class)
class MainActivityLaunchTest {
    private val vault = VaultTestRule(VaultTestRule.Initial.EMPTY)
    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(vault).around(composeRule)

    @Test
    fun firstLaunchShowsTheNoRecoveryWarningWithoutVaultContent() {
        composeRule.waitForTag(SetupTags.WARNING, timeoutMs = 5_000)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.setup_warning_title)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.setup_warning_loss)).assertIsDisplayed()
        composeRule.onNodeWithTag(LockScreenTags.ROOT).assertDoesNotExist()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.gallery_title)).assertDoesNotExist()
        TopLevelDestination.entries.forEach { destination ->
            composeRule.onNodeWithTag(VaultNavTags.item(destination)).assertDoesNotExist()
        }
    }
}
