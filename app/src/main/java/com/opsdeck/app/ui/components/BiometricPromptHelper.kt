package com.opsdeck.app.ui.components

import android.content.Context
import android.widget.Toast
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

object BiometricPromptHelper {

    fun isBiometricAvailable(context: Context): Boolean {
        val biometricManager = BiometricManager.from(context)
        return when (biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK)) {
            BiometricManager.BIOMETRIC_SUCCESS -> true
            else -> false
        }
    }

    /** Biometrics or the device screen lock (PIN/pattern/password): the only unlock path when the app PIN is unreadable. */
    fun isDeviceAuthAvailable(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(DEVICE_AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    private const val DEVICE_AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

    fun showBiometricPrompt(
        activity: FragmentActivity,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
        allowDeviceCredential: Boolean = false
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            return
        }
        if (!activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            onError("Window not focused — tap fingerprint icon to retry")
            return
        }
        val executor = ContextCompat.getMainExecutor(activity)

        val biometricPrompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    // Tapping "Use PIN" or dismissing the prompt is a deliberate choice, not an error to report
                    val userDismissed = errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                        errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                        errorCode == BiometricPrompt.ERROR_CANCELED
                    if (!userDismissed) onError(errString.toString())
                }

                override fun onAuthenticationFailed() {
                    super.onAuthenticationFailed()
                    onError("Fingerprint not recognized. Please try again.")
                }
            }
        )

        val promptInfo = if (allowDeviceCredential) {
            // A device-credential prompt has its own fallback, so it must not set a negative button
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("OpsDeck Unlock")
                .setSubtitle("PIN data unavailable: use your fingerprint, face or screen lock")
                .setAllowedAuthenticators(DEVICE_AUTHENTICATORS)
                .build()
        } else {
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("OpsDeck Unlock")
                .setSubtitle("Authenticate using your Fingerprint or Face ID")
                .setNegativeButtonText("Use PIN")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK)
                .build()
        }

        try {
            biometricPrompt.authenticate(promptInfo)
        } catch (e: Exception) {
            Toast.makeText(activity, "Biometric Prompt: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
            onError(e.localizedMessage ?: "Biometric Error")
        }
    }
}
