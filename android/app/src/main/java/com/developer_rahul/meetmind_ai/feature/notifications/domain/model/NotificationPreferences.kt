package com.developer_rahul.meetmind_ai.feature.notifications.domain.model

/**
 * Server-side notification preferences. The backend gates push delivery on these values, so they
 * must be kept in sync with the switches shown in Settings.
 */
data class NotificationPreferences(
    val meetingReminders: Boolean = true,
    val meetingStarted: Boolean = true,
    val chatMessages: Boolean = true,
    val aiInsights: Boolean = true,
    val pushEnabled: Boolean = true
)
