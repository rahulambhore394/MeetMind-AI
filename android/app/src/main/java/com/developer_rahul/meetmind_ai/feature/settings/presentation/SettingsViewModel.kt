package com.developer_rahul.meetmind_ai.feature.settings.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.developer_rahul.meetmind_ai.core.network.model.NetworkResult
import com.developer_rahul.meetmind_ai.core.preferences.MeetMindPreferences
import com.developer_rahul.meetmind_ai.feature.notifications.domain.model.NotificationPreferences
import com.developer_rahul.meetmind_ai.feature.notifications.domain.repository.NotificationRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Keeps the notification switches in Settings in sync with the backend.
 *
 * The backend decides whether to deliver a push from its own stored preferences, so a toggle that
 * only writes local storage silently does nothing. Each change is written locally for immediate
 * feedback and then pushed to the server; the server response is authoritative.
 */
class SettingsViewModel(
    private val notificationRepository: NotificationRepository,
    private val preferences: MeetMindPreferences
) : ViewModel() {

    private val _notificationPreferences = MutableStateFlow(NotificationPreferences())
    val notificationPreferences: StateFlow<NotificationPreferences> = _notificationPreferences.asStateFlow()

    private val _notificationSyncError = MutableStateFlow<String?>(null)
    val notificationSyncError: StateFlow<String?> = _notificationSyncError.asStateFlow()

    /** Loads the server-side preferences and mirrors them into local storage. */
    fun loadNotificationPreferences() {
        viewModelScope.launch {
            when (val result = notificationRepository.getPreferences()) {
                is NetworkResult.Success -> {
                    _notificationPreferences.value = result.data
                    preferences.applyNotificationPreferences(
                        meetingReminders = result.data.meetingReminders,
                        aiInsights = result.data.aiInsights,
                        chatMessages = result.data.chatMessages
                    )
                    _notificationSyncError.value = null
                }
                is NetworkResult.Error -> {
                    _notificationSyncError.value = result.error.message ?: "Could not load notification settings"
                }
                NetworkResult.Loading -> Unit
            }
        }
    }

    fun setMeetingReminders(enabled: Boolean) {
        preferences.setMeetingReminders(enabled)
        persist(_notificationPreferences.value.copy(meetingReminders = enabled))
    }

    fun setAiInsights(enabled: Boolean) {
        preferences.setAiSummaryAlerts(enabled)
        persist(_notificationPreferences.value.copy(aiInsights = enabled))
    }

    fun setChatMessages(enabled: Boolean) {
        preferences.setChatAlerts(enabled)
        persist(_notificationPreferences.value.copy(chatMessages = enabled))
    }

    private fun persist(updated: NotificationPreferences) {
        _notificationPreferences.value = updated
        viewModelScope.launch {
            when (val result = notificationRepository.updatePreferences(updated)) {
                is NetworkResult.Success -> {
                    _notificationPreferences.value = result.data
                    _notificationSyncError.value = null
                }
                is NetworkResult.Error -> {
                    _notificationSyncError.value = "Saved on this device only — the server could not be updated"
                }
                NetworkResult.Loading -> Unit
            }
        }
    }
}
