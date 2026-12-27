package com.developer_rahul.meetmind_ai.feature.profile.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.developer_rahul.meetmind_ai.core.network.model.NetworkResult
import com.developer_rahul.meetmind_ai.core.network.token.TokenProvider
import com.developer_rahul.meetmind_ai.feature.meetings.data.repository.MeetingRepository
import com.developer_rahul.meetmind_ai.feature.profile.data.remote.UserApiService
import com.developer_rahul.meetmind_ai.feature.profile.data.remote.dto.UserProfileDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProfileUiState(
    val userProfile: UserProfileDto? = null,
    val totalMeetingsCount: Int = 0,
    val totalCompletedMeetingsCount: Int = 0,
    val totalUpcomingMeetingsCount: Int = 0,
    val isLoading: Boolean = false,
    val error: String? = null,
    val isUpdating: Boolean = false,
    val updateSuccess: Boolean = false
)

class ProfileViewModel(
    private val userApiService: UserApiService? = null,
    private val tokenProvider: TokenProvider? = null,
    private val meetingRepository: MeetingRepository? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(ProfileUiState())
    val uiState = _uiState.asStateFlow()

    init {
        loadUserProfile()
        loadRealtimeStats()
    }

    fun loadUserProfile() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            val storedUserId = tokenProvider?.getUserId() ?: -1L
            val storedName = tokenProvider?.getUserName()
            val storedEmail = tokenProvider?.getUserEmail()

            try {
                val apiProfile = userApiService?.getCurrentUser()
                if (apiProfile != null) {
                    apiProfile.name?.let { tokenProvider?.saveUserName(it) }
                    apiProfile.email?.let { tokenProvider?.saveUserEmail(it) }
                    _uiState.update { it.copy(isLoading = false, userProfile = apiProfile) }
                } else {
                    val fallbackProfile = UserProfileDto(
                        id = if (storedUserId != -1L) storedUserId else null,
                        name = storedName ?: "Logged-in User",
                        email = storedEmail ?: "user@meetmind.ai"
                    )
                    _uiState.update { it.copy(isLoading = false, userProfile = fallbackProfile) }
                }
            } catch (e: Exception) {
                val fallbackProfile = UserProfileDto(
                    id = if (storedUserId != -1L) storedUserId else null,
                    name = storedName ?: "Logged-in User",
                    email = storedEmail ?: "user@meetmind.ai"
                )
                _uiState.update { it.copy(isLoading = false, userProfile = fallbackProfile) }
            }
        }
    }

    private fun loadRealtimeStats() {
        viewModelScope.launch {
            if (meetingRepository != null) {
                when (val result = meetingRepository.getAllMeetings()) {
                    is NetworkResult.Success -> {
                        val meetings = result.data
                        _uiState.update {
                            it.copy(
                                totalMeetingsCount = meetings.size,
                                totalCompletedMeetingsCount = meetings.count {
                                    it.status == com.developer_rahul.meetmind_ai.feature.meetings.domain.model.MeetingStatus.ENDED
                                },
                                totalUpcomingMeetingsCount = meetings.count {
                                    it.status == com.developer_rahul.meetmind_ai.feature.meetings.domain.model.MeetingStatus.SCHEDULED ||
                                        it.status == com.developer_rahul.meetmind_ai.feature.meetings.domain.model.MeetingStatus.LIVE
                                }
                            )
                        }
                    }
                    else -> {}
                }
            }
        }
    }

    fun updateProfile(name: String, email: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isUpdating = true, error = null, updateSuccess = false) }
            val service = userApiService
            if (service == null) {
                _uiState.update {
                    it.copy(isUpdating = false, error = "Profile editing is unavailable right now.")
                }
                return@launch
            }
            try {
                val updated = service.updateCurrentUser(UserProfileDto(name = name, email = email))
                tokenProvider?.saveUserName(name)
                tokenProvider?.saveUserEmail(email)
                _uiState.update {
                    it.copy(isUpdating = false, userProfile = updated, updateSuccess = true)
                }
            } catch (e: Exception) {
                // The server rejected the change: report it instead of pretending it saved.
                _uiState.update {
                    it.copy(
                        isUpdating = false,
                        error = e.localizedMessage ?: "Could not save your profile. Please try again."
                    )
                }
            }
        }
    }
}
