package dev.myvault

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.core.designsystem.component.EmptyState
import dev.myvault.core.designsystem.component.ErrorState
import dev.myvault.core.designsystem.component.LoadingState
import dev.myvault.core.designsystem.component.PinInputTags
import dev.myvault.core.designsystem.component.PinPad
import dev.myvault.core.designsystem.component.StatusStateTags
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.core.designsystem.theme.VaultTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DesignSystemComponentsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun emptyStateShowsTitleAndMessage() {
        composeRule.setContent {
            VaultTheme { EmptyState(icon = VaultIcons.Gallery, title = "Title", message = "Message") }
        }
        composeRule.onNodeWithTag(StatusStateTags.EMPTY).assertIsDisplayed()
        composeRule.onNodeWithText("Title").assertIsDisplayed()
        composeRule.onNodeWithText("Message").assertIsDisplayed()
    }

    @Test
    fun loadingStateIsDisplayed() {
        composeRule.setContent { VaultTheme { LoadingState() } }
        composeRule.onNodeWithTag(StatusStateTags.LOADING).assertIsDisplayed()
    }

    @Test
    fun errorStateRetryInvokesCallback() {
        var retries = 0
        composeRule.setContent { VaultTheme { ErrorState(message = "Message", onRetry = { retries++ }) } }

        composeRule.onNodeWithText(context.getString(R.string.action_retry)).performClick()

        assertEquals(1, retries)
        composeRule.onNodeWithText(context.getString(R.string.status_error_title)).assertIsDisplayed()
    }

    @Test
    fun pinPadEmitsEveryDigitAndBackspace() {
        val digits = mutableListOf<Int>()
        var backspaces = 0
        composeRule.setContent {
            VaultTheme { PinPad(onDigit = { digits += it }, onBackspace = { backspaces++ }) }
        }

        (0..9).forEach { composeRule.onNodeWithTag(PinInputTags.digit(it)).performClick() }
        composeRule.onNodeWithTag(PinInputTags.BACKSPACE).performClick()

        assertEquals((0..9).toList(), digits)
        assertEquals(1, backspaces)
    }

    @Test
    fun disabledPinPadIgnoresInput() {
        val digits = mutableListOf<Int>()
        composeRule.setContent {
            VaultTheme { PinPad(onDigit = { digits += it }, onBackspace = {}, enabled = false) }
        }

        composeRule.onNodeWithTag(PinInputTags.digit(1)).performClick()

        assertEquals(emptyList<Int>(), digits)
    }
}
