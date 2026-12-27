package com.developer_rahul.meetmind_ai.core.security

import android.content.Context
import android.util.Log
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.developer_rahul.meetmind_ai.core.preferences.MeetMindPreferences

/**
 * Pure decision logic for the app lock, extracted so it can be unit tested
 * without an Android runtime.
 */
object AppLockPolicy {

    /** The lock is active when the user enabled either the passcode or the biometric switch. */
    fun isEnabled(passcodeLockEnabled: Boolean, biometricAuthEnabled: Boolean): Boolean =
        passcodeLockEnabled || biometricAuthEnabled

    /** The app must stay behind the lock screen until the user authenticates in this session. */
    fun shouldLock(lockEnabled: Boolean, authenticatedThisSession: Boolean): Boolean =
        lockEnabled && !authenticatedThisSession

    /** Biometric authentication is only offered when the user explicitly enabled it. */
    fun allowedAuthenticators(biometricAuthEnabled: Boolean): Int =
        if (biometricAuthEnabled) {
            BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        }
}

/**
 * Real enforcement for the "App Passcode Lock" / "Biometric Authentication" switches.
 *
 * Uses [BiometricPrompt] with the device credential (PIN / pattern / password) as the
 * fallback authenticator, so the lock is backed by the OS keystore instead of a flag
 * that is merely stored in preferences.
 */
object AppLockManager {

    private const val TAG = "AppLockManager"

    /** True when the device can satisfy the configured authentication method. */
    fun canAuthenticate(context: Context, prefs: MeetMindPreferences): Boolean {
        val authenticators = AppLockPolicy.allowedAuthenticators(prefs.biometricAuthEnabled.value)
        val result = BiometricManager.from(context).canAuthenticate(authenticators)
        return result == BiometricManager.BIOMETRIC_SUCCESS
    }

    /**
     * Validates that the device can satisfy the lock before the user switches it on.
     * Returns null when the toggle may be enabled, otherwise a user facing message.
     */
    fun validateEnable(context: Context, biometricEnabled: Boolean): String? {
        val authenticators = AppLockPolicy.allowedAuthenticators(biometricEnabled)
        val result = BiometricManager.from(context).canAuthenticate(authenticators)
        return if (result == BiometricManager.BIOMETRIC_SUCCESS) null else describe(result, biometricEnabled)
    }

    /**
     * Shows the system authentication prompt. [onFailure] is invoked with a user
     * readable message when authentication is impossible on this device.
     */
    fun prompt(
        activity: FragmentActivity,
        prefs: MeetMindPreferences,
        title: String = "Unlock MeetMind AI",
        subtitle: String = "Confirm it's you to continue",
        onUnlocked: () -> Unit,
        onFailure: (String) -> Unit = {}
    ) {
        val authenticators = AppLockPolicy.allowedAuthenticators(prefs.biometricAuthEnabled.value)
        val canAuthenticate = BiometricManager.from(activity).canAuthenticate(authenticators)
        if (canAuthenticate != BiometricManager.BIOMETRIC_SUCCESS) {
            onFailure(describe(canAuthenticate, prefs.biometricAuthEnabled.value))
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                Log.d(TAG, "App unlocked")
                onUnlocked()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                // Cancelling the prompt keeps the app locked; the lock screen offers a retry.
                Log.w(TAG, "Authentication error $errorCode: $errString")
            }

            override fun onAuthenticationFailed() {
                Log.w(TAG, "Authentication attempt failed")
            }
        }

        val prompt = BiometricPrompt(activity, executor, callback)
        val builder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(authenticators)

        // A negative button may only be set for biometric-only authentication; the
        // system supplies its own cancel affordance when a device credential is allowed.
        if (authenticators == BiometricManager.Authenticators.BIOMETRIC_WEAK) {
            builder.setNegativeButtonText("Cancel")
        }

        prompt.authenticate(builder.build())
    }

    private fun describe(canAuthenticate: Int, biometricEnabled: Boolean): String = when (canAuthenticate) {
        BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE ->
            "This device has no biometric hardware. Use a device PIN or pattern instead."
        BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE ->
            "Biometric hardware is temporarily unavailable. Try again in a moment."
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
            if (biometricEnabled) {
                "No fingerprint or face is enrolled. Add one in system settings, or set a screen lock."
            } else {
                "Set a screen lock (PIN, pattern or password) to use app lock."
            }
        BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED ->
            "A security update is required before app lock can be used."
        BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED ->
            "App lock is not supported with the current screen lock configuration."
        else -> "App lock is unavailable on this device."
    }
}
