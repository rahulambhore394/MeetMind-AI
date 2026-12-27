package com.developer_rahul.meetmind_ai.feature.representative.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.developer_rahul.meetmind_ai.core.network.model.NetworkResult
import com.developer_rahul.meetmind_ai.feature.meetings.data.repository.MeetingRepository
import com.developer_rahul.meetmind_ai.feature.meetings.domain.model.Meeting
import com.developer_rahul.meetmind_ai.feature.meetings.domain.model.MeetingStatus
import com.developer_rahul.meetmind_ai.feature.representative.domain.model.AiRepresentative
import com.developer_rahul.meetmind_ai.feature.representative.domain.model.PredefinedQa
import com.developer_rahul.meetmind_ai.feature.representative.domain.repository.LiveRepresentativeRepository
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class ConfigureAiRepViewModel(
    private val meetingRepository: MeetingRepository,
    private val representativeRepository: LiveRepresentativeRepository,
    private val initialMeetingId: Long? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(ConfigureAiRepUiState())
    val uiState: StateFlow<ConfigureAiRepUiState> = _uiState.asStateFlow()

    init {
        loadUpcomingMeetings()
        if (initialMeetingId != null && initialMeetingId > 0L) {
            loadExistingRepresentative(initialMeetingId)
        }
    }

    private fun loadExistingRepresentative(meetingId: Long) {
        viewModelScope.launch {
            val mResult = meetingRepository.getMeeting(meetingId)
            if (mResult is NetworkResult.Success) {
                _uiState.update { it.copy(selectedMeeting = mResult.data) }
            }

            val result = representativeRepository.getRepresentative(meetingId)
            if (result is NetworkResult.Success) {
                val rep = result.data
                _uiState.update {
                    it.copy(
                        representative = rep,
                        monitoredTopics = rep.monitoredTopics.joinToString(", "),
                        monitoredQuestions = rep.monitoredQuestions.joinToString(", "),
                        importantPeople = rep.importantPeople.joinToString(", "),
                        avatarPhotoBase64 = rep.avatarUrl,
                        predefinedQaList = rep.predefinedQa
                    )
                }
            }
        }
    }

    private fun loadUpcomingMeetings() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMeetings = true) }
            val result = meetingRepository.getAllMeetings()
            when (result) {
                is NetworkResult.Success -> {
                    val meetingsList: List<Meeting> = result.data
                    val upcoming = meetingsList.filter { 
                        it.status == MeetingStatus.SCHEDULED || it.status == MeetingStatus.LIVE 
                    }
                    val validMeetings = if (upcoming.isNotEmpty()) upcoming else meetingsList
                    val preselected = if (initialMeetingId != null && initialMeetingId > 0L) {
                        meetingsList.firstOrNull { it.id == initialMeetingId }
                    } else {
                        _uiState.value.selectedMeeting ?: validMeetings.firstOrNull()
                    }

                    _uiState.update { 
                        it.copy(
                            upcomingMeetings = validMeetings, 
                            selectedMeeting = preselected ?: it.selectedMeeting,
                            isLoadingMeetings = false
                        ) 
                    }
                }
                is NetworkResult.Error -> {
                    _uiState.update { it.copy(isLoadingMeetings = false, error = result.error.message) }
                }
                else -> {
                    _uiState.update { it.copy(isLoadingMeetings = false) }
                }
            }
        }
    }

    fun setError(msg: String?) {
        _uiState.update { it.copy(error = msg) }
    }

    fun consumeSaveSuccess() {
        _uiState.update { it.copy(saveSuccess = false) }
    }

    fun loadForMeeting(meetingId: Long?) {
        _uiState.update { it.copy(saveSuccess = false, error = null) }
        if (meetingId != null && meetingId > 0L) {
            loadExistingRepresentative(meetingId)
        }
    }

    fun selectMeeting(meeting: Meeting) {
        _uiState.update { it.copy(selectedMeeting = meeting, error = null) }
        loadExistingRepresentative(meeting.id)
    }

    fun updateTopics(topics: String) {
        _uiState.update { it.copy(monitoredTopics = topics) }
    }

    fun updateQuestions(questions: String) {
        _uiState.update { it.copy(monitoredQuestions = questions) }
    }

    fun updateImportantPeople(people: String) {
        _uiState.update { it.copy(importantPeople = people) }
    }

    fun setAvatarPhoto(base64: String?) {
        _uiState.update { it.copy(avatarPhotoBase64 = base64) }
    }

    fun addPredefinedQa(question: String, answer: String) {
        if (question.isBlank() || answer.isBlank()) return
        val current = _uiState.value.predefinedQaList.toMutableList()
        current.add(PredefinedQa(question = question.trim(), answer = answer.trim()))
        _uiState.update { it.copy(predefinedQaList = current) }
    }

    fun removePredefinedQa(index: Int) {
        val current = _uiState.value.predefinedQaList.toMutableList()
        if (index in current.indices) {
            current.removeAt(index)
            _uiState.update { it.copy(predefinedQaList = current) }
        }
    }

    fun updatePredefinedQa(index: Int, question: String, answer: String) {
        val current = _uiState.value.predefinedQaList.toMutableList()
        if (index in current.indices) {
            current[index] = PredefinedQa(question = question.trim(), answer = answer.trim())
            _uiState.update { it.copy(predefinedQaList = current) }
        }
    }

    fun saveConfiguration() {
        val meetingId = _uiState.value.selectedMeeting?.id
        if (meetingId == null || meetingId <= 0L) {
            _uiState.update { it.copy(error = "Please select a target meeting for the AI Proxy.") }
            return
        }
        
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true, error = null) }
            val topics = _uiState.value.monitoredTopics.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val questions = _uiState.value.monitoredQuestions.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val people = _uiState.value.importantPeople.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val avatarPhoto = _uiState.value.avatarPhotoBase64
            val predefinedQa = _uiState.value.predefinedQaList
            
            val result = representativeRepository.createRepresentative(
                meetingId = meetingId,
                monitoredTopics = topics,
                monitoredQuestions = questions,
                importantPeople = people,
                avatarUrl = avatarPhoto,
                predefinedQa = predefinedQa
            )
            
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update { it.copy(isSaving = false, saveSuccess = true, representative = result.data) }
                }
                is NetworkResult.Error -> {
                    _uiState.update { it.copy(isSaving = false, error = result.error.message) }
                }
                else -> {
                    _uiState.update { it.copy(isSaving = false) }
                }
            }
        }
    }

    fun uploadMedia(mediaPath: String) {
        val meetingId = _uiState.value.selectedMeeting?.id ?: return
        val repId = _uiState.value.representative?.id ?: return
        
        viewModelScope.launch {
            _uiState.update { it.copy(isUploadingMedia = true) }
            val result = representativeRepository.uploadMedia(meetingId, repId, mediaPath)
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update { it.copy(isUploadingMedia = false, representative = result.data) }
                }
                is NetworkResult.Error -> {
                    _uiState.update { it.copy(isUploadingMedia = false, error = result.error.message) }
                }
                else -> {
                    _uiState.update { it.copy(isUploadingMedia = false) }
                }
            }
        }
    }
}

data class ConfigureAiRepUiState(
    val upcomingMeetings: List<Meeting> = emptyList(),
    val selectedMeeting: Meeting? = null,
    val monitoredTopics: String = "",
    val monitoredQuestions: String = "",
    val importantPeople: String = "",
    val avatarPhotoBase64: String? = null,
    val predefinedQaList: List<PredefinedQa> = emptyList(),
    val isLoadingMeetings: Boolean = false,
    val isSaving: Boolean = false,
    val saveSuccess: Boolean = false,
    val isUploadingMedia: Boolean = false,
    val representative: AiRepresentative? = null,
    val error: String? = null
)
