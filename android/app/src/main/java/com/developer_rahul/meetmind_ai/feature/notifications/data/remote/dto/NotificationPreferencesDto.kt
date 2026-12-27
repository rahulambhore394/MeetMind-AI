package com.developer_rahul.meetmind_ai.feature.notifications.data.remote.dto

import com.developer_rahul.meetmind_ai.feature.notifications.domain.model.NotificationPreferences
import kotlinx.serialization.Serializable

@Serializable
data class NotificationPreferencesDto(
    val meetingReminders: Boolean = true,
    val meetingStarted: Boolean = true,
    val chatMessages: Boolean = true,
    val aiInsights: Boolean = true,
    val pushEnabled: Boolean = true
) {
    fun toDomain(): NotificationPreferences = NotificationPreferences(
        meetingReminders = meetingReminders,
        meetingStarted = meetingStarted,
        chatMessages = chatMessages,
        aiInsights = aiInsights,
        pushEnabled = pushEnabled
    )

    companion object {
        fun fromDomain(prefs: NotificationPreferences): NotificationPreferencesDto =
            NotificationPreferencesDto(
                meetingReminders = prefs.meetingReminders,
                meetingStarted = prefs.meetingStarted,
                chatMessages = prefs.chatMessages,
                aiInsights = prefs.aiInsights,
                pushEnabled = prefs.pushEnabled
            )
    }
}
