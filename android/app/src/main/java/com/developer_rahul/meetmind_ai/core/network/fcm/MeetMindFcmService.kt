package com.developer_rahul.meetmind_ai.core.network.fcm

import android.util.Log
import com.developer_rahul.meetmind_ai.MeetMindApplication
import com.developer_rahul.meetmind_ai.core.notifications.MeetMindNotificationManager
import com.developer_rahul.meetmind_ai.feature.notifications.domain.model.Notification
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MeetMindFcmService : FirebaseMessagingService() {

    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.IO + job)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d("FCM", "New token: $token")
        
        val app = application as MeetMindApplication
        scope.launch {
            try {
                app.container.notificationRepository.registerDevice(token)
            } catch (e: Exception) {
                Log.e("FCM", "Failed to register device token: ${e.message}")
            }
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        Log.d("FCM", "Message received: ${message.data}")

        val data = message.data
        val title = message.notification?.title ?: data.get("title") ?: "MeetMind AI"
        val body = message.notification?.body ?: data.get("body") ?: "New notification"
        val type = data.get("type") ?: "SYSTEM"
        val meetingId = data.get("meetingId")

        showNotification(title, body, type, meetingId)
    }

    private fun showNotification(title: String, body: String, type: String, meetingId: String?) {
        // Reuse the same channel + user-preference pipeline as in-app notifications so an
        // FCM push respects the Settings toggles and lands in the documented channels.
        val notification = Notification(
            id = System.currentTimeMillis(),
            userId = 0L,
            type = type,
            title = title,
            body = body,
            relatedMeetingId = meetingId?.toLongOrNull(),
            relatedRepresentativeId = null,
            isRead = false,
            createdAt = ""
        )
        MeetMindNotificationManager.initNotificationChannels(applicationContext)
        MeetMindNotificationManager.showSystemNotification(applicationContext, notification)
    }

    override fun onDestroy() {
        super.onDestroy()
        job.cancel()
    }
}
