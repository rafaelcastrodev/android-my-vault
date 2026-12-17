package dev.myvault.testing

import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import dev.myvault.core.designsystem.component.PinInputTags

fun SemanticsNodeInteractionsProvider.typePin(digits: String) {
    digits.forEach { onNodeWithTag(PinInputTags.digit(it - '0')).performClick() }
}

fun ComposeTestRule.waitForTag(
    tag: String,
    timeoutMs: Long = VaultTestRule.UNLOCK_TIMEOUT_MS,
) = waitUntil(timeoutMs) { onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

fun ComposeTestRule.waitForText(
    text: String,
    timeoutMs: Long = VaultTestRule.UNLOCK_TIMEOUT_MS,
) = waitUntil(timeoutMs) { onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
