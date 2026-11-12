package com.developer_rahul.meetmind_ai.feature.intelligence.data.repository

import com.developer_rahul.meetmind_ai.core.network.model.NetworkResult
import com.developer_rahul.meetmind_ai.feature.intelligence.data.remote.dto.SummaryDetailResponseDto
import kotlinx.coroutines.flow.SharedFlow

interface IntelligenceRepository {
    val intelligenceEvents: SharedFlow<Map<String, String>>
    suspend fun getSummary(meetingId: String): NetworkResult<SummaryDetailResponseDto>
    suspend fun getSummary(meetingId: Long): NetworkResult<SummaryDetailResponseDto> = getSummary(meetingId.toString())
    suspend fun triggerAnalysis(meetingId: String, transcriptId: Long): NetworkResult<SummaryDetailResponseDto>
    suspend fun triggerAnalysis(meetingId: Long, transcriptId: Long): NetworkResult<SummaryDetailResponseDto> = triggerAnalysis(meetingId.toString(), transcriptId)
    suspend fun updateActionItemStatus(meetingId: String, actionItemId: Long, status: String): NetworkResult<com.developer_rahul.meetmind_ai.feature.intelligence.data.remote.dto.ActionItemResponseDto>
    suspend fun updateActionItemStatus(meetingId: Long, actionItemId: Long, status: String): NetworkResult<com.developer_rahul.meetmind_ai.feature.intelligence.data.remote.dto.ActionItemResponseDto> = updateActionItemStatus(meetingId.toString(), actionItemId, status)
    suspend fun getDecisions(meetingId: String): NetworkResult<List<String>>
    suspend fun getDecisions(meetingId: Long): NetworkResult<List<String>> = getDecisions(meetingId.toString())
    suspend fun addDecision(meetingId: String, decision: String): NetworkResult<List<String>>
    suspend fun addDecision(meetingId: Long, decision: String): NetworkResult<List<String>> = addDecision(meetingId.toString(), decision)
    suspend fun deleteDecision(meetingId: String, index: Int): NetworkResult<List<String>>
    suspend fun deleteDecision(meetingId: Long, index: Int): NetworkResult<List<String>> = deleteDecision(meetingId.toString(), index)
    suspend fun getChapters(meetingId: String): NetworkResult<List<com.developer_rahul.meetmind_ai.feature.intelligence.data.remote.dto.TopicChapterDto>>
    suspend fun getChapters(meetingId: Long): NetworkResult<List<com.developer_rahul.meetmind_ai.feature.intelligence.data.remote.dto.TopicChapterDto>> = getChapters(meetingId.toString())
    suspend fun getParkingLot(meetingId: String): NetworkResult<List<com.developer_rahul.meetmind_ai.feature.intelligence.data.remote.dto.ParkingQuestionDto>>
    suspend fun getParkingLot(meetingId: Long): NetworkResult<List<com.developer_rahul.meetmind_ai.feature.intelligence.data.remote.dto.ParkingQuestionDto>> = getParkingLot(meetingId.toString())
    suspend fun addParkingQuestion(meetingId: String, question: String, askedBy: String = "Team", status: String = "UNANSWERED"): NetworkResult<List<com.developer_rahul.meetmind_ai.feature.intelligence.data.remote.dto.ParkingQuestionDto>>
    suspend fun addParkingQuestion(meetingId: Long, question: String, askedBy: String = "Team", status: String = "UNANSWERED"): NetworkResult<List<com.developer_rahul.meetmind_ai.feature.intelligence.data.remote.dto.ParkingQuestionDto>> = addParkingQuestion(meetingId.toString(), question, askedBy, status)
    suspend fun updateParkingQuestionStatus(meetingId: String, index: Int, status: String, notes: String? = null): NetworkResult<List<com.developer_rahul.meetmind_ai.feature.intelligence.data.remote.dto.ParkingQuestionDto>>
    suspend fun updateParkingQuestionStatus(meetingId: Long, index: Int, status: String, notes: String? = null): NetworkResult<List<com.developer_rahul.meetmind_ai.feature.intelligence.data.remote.dto.ParkingQuestionDto>> = updateParkingQuestionStatus(meetingId.toString(), index, status, notes)
    suspend fun deleteParkingQuestion(meetingId: String, index: Int): NetworkResult<List<com.developer_rahul.meetmind_ai.feature.intelligence.data.remote.dto.ParkingQuestionDto>>
    suspend fun deleteParkingQuestion(meetingId: Long, index: Int): NetworkResult<List<com.developer_rahul.meetmind_ai.feature.intelligence.data.remote.dto.ParkingQuestionDto>> = deleteParkingQuestion(meetingId.toString(), index)
    suspend fun askAssistant(meetingId: String, question: String): NetworkResult<String>
    suspend fun askAssistant(meetingId: Long, question: String): NetworkResult<String> = askAssistant(meetingId.toString(), question)
    fun subscribeToIntelligence(meetingId: Long)
    fun unsubscribeFromIntelligence(meetingId: Long)
}
