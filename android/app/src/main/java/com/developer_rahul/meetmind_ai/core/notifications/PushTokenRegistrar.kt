package com.developer_rahul.meetmind_ai.core.notifications

import android.content.Context
import android.util.Log
import com.developer_rahul.meetmind_ai.feature.notifications.domain.repository.NotificationRepository
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Registers the device with the backend as soon as an authenticated session exists.
 *
 * `FirebaseMessagingService.onNewToken` only fires when the token rotates, so without
 * this the device would never be registered after a fresh login. When Firebase is not
 * configured (no `google-services.json` in the build) the call is a no-op instead of a
 * crash, so the rest of the app keeps working.
 */
object PushTokenRegistrar {

    private const val TAG = "PushTokenRegistrar"

    suspend fun registerIfAvailable(
        context: Context,
        repository: NotificationRepository
    ): Boolean {
        if (FirebaseApp.getApps(context).isEmpty()) {
            Log.d(TAG, "Firebase is not configured in this build — skipping push registration")
            return false
        }

        val token = try {
            awaitToken()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to obtain an FCM token: ${e.message}")
            return false
        }

        if (token.isNullOrBlank()) {
            Log.w(TAG, "FCM returned an empty token")
            return false
        }

        return try {
            when (val result = repository.registerDevice(token)) {
                is com.developer_rahul.meetmind_ai.core.network.model.NetworkResult.Success -> {
                    Log.d(TAG, "Device registered for push notifications")
                    true
                }
                is com.developer_rahul.meetmind_ai.core.network.model.NetworkResult.Error -> {
                    Log.w(TAG, "Backend rejected device registration: ${result.error.message}")
                    false
                }
                else -> false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register device: ${e.message}")
            false
        }
    }

    private suspend fun awaitToken(): String? = suspendCancellableCoroutine { continuation ->
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (continuation.isActive) {
                continuation.resume(if (task.isSuccessful) task.result else null)
            }
        }
    }
}
