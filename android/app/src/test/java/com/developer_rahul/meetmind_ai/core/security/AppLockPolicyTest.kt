package com.developer_rahul.meetmind_ai.core.security

import androidx.biometric.BiometricManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The app lock must never trap a user behind a screen they cannot satisfy, and must
 * never silently grant access when either switch is on.
 */
class AppLockPolicyTest {

    @Test
    fun lockIsDisabledWhenBothSwitchesAreOff() {
        assertFalse(AppLockPolicy.isEnabled(passcodeLockEnabled = false, biometricAuthEnabled = false))
    }

    @Test
    fun lockIsEnabledByEitherSwitch() {
        assertTrue(AppLockPolicy.isEnabled(passcodeLockEnabled = true, biometricAuthEnabled = false))
        assertTrue(AppLockPolicy.isEnabled(passcodeLockEnabled = false, biometricAuthEnabled = true))
    }

    @Test
    fun lockAppliesOnlyBeforeAuthenticationInTheSession() {
        assertTrue(AppLockPolicy.shouldLock(lockEnabled = true, authenticatedThisSession = false))
        assertFalse(AppLockPolicy.shouldLock(lockEnabled = true, authenticatedThisSession = true))
        assertFalse(AppLockPolicy.shouldLock(lockEnabled = false, authenticatedThisSession = false))
    }

    @Test
    fun biometricSwitchBroadensTheAllowedAuthenticators() {
        assertEquals(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            AppLockPolicy.allowedAuthenticators(biometricAuthEnabled = true)
        )
        assertEquals(
            BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            AppLockPolicy.allowedAuthenticators(biometricAuthEnabled = false)
        )
    }
}
