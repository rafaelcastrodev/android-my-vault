package dev.myvault.feature.lock

import androidx.biometric.AuthenticationRequest
import androidx.biometric.AuthenticationResult
import androidx.biometric.BiometricPrompt
import androidx.biometric.compose.rememberAuthenticationLauncher
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import javax.crypto.Cipher

/** Errors that mean the user closed the prompt; they need no message. */
private val DISMISSAL_ERRORS =
    setOf(
        BiometricPrompt.ERROR_USER_CANCELED,
        BiometricPrompt.ERROR_NEGATIVE_BUTTON,
        BiometricPrompt.ERROR_CANCELED,
    )

/**
 * Shows `BiometricPrompt` (`BIOMETRIC_STRONG`, `CryptoObject` with [cipher])
 * whenever [cipher] is not null and the screen is resumed, so a request made
 * while the app is in the background waits for its return. [onShown] is
 * called when the prompt is launched; the caller clears [cipher] there.
 * The prompt is a system window; nothing of the vault is shown in it.
 */
@Composable
fun BiometricPromptEffect(
    cipher: Cipher?,
    title: String,
    negativeText: String,
    onShown: () -> Unit,
    onSucceeded: () -> Unit,
    onDismissed: (isError: Boolean) -> Unit,
) {
    val currentOnSucceeded by rememberUpdatedState(onSucceeded)
    val currentOnDismissed by rememberUpdatedState(onDismissed)
    val currentOnShown by rememberUpdatedState(onShown)
    val launcher =
        rememberAuthenticationLauncher { result ->
            when (result) {
                is AuthenticationResult.Success -> currentOnSucceeded()
                is AuthenticationResult.Error -> currentOnDismissed(result.errorCode !in DISMISSAL_ERRORS)
                is AuthenticationResult.CustomFallbackSelected -> currentOnDismissed(false)
            }
        }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow
        .collectAsStateWithLifecycle()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(cipher, resumed) {
        if (cipher == null || !resumed) return@LaunchedEffect
        currentOnShown()
        launcher.launch(
            AuthenticationRequest.biometricRequest(
                title,
                AuthenticationRequest.Biometric.Fallback.CustomOption(negativeText),
            ) {
                setMinStrength(AuthenticationRequest.Biometric.Strength.Class3(BiometricPrompt.CryptoObject(cipher)))
                setIsConfirmationRequired(false)
            },
        )
    }
}
