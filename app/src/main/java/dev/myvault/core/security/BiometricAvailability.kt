package dev.myvault.core.security

import android.content.Context
import androidx.biometric.BiometricManager

/** Whether a `BIOMETRIC_STRONG` sensor with an enrolled biometric can authorize `K_bio` now. */
fun interface BiometricAvailability {
    fun canUseStrongBiometrics(): Boolean
}

class AndroidBiometricAvailability(
    context: Context,
) : BiometricAvailability {
    private val manager = BiometricManager.from(context.applicationContext)

    override fun canUseStrongBiometrics(): Boolean =
        manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
}
