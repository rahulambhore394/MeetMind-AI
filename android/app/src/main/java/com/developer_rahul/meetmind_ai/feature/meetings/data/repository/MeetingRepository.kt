package com.developer_rahul.meetmind_ai.feature.meetings.data.repository

import com.developer_rahul.meetmind_ai.core.network.model.NetworkResult
import com.developer_rahul.meetmind_ai.feature.meetings.data.remote.dto.BatchInviteResponseDto
import com.developer_rahul.meetmind_ai.feature.meetings.data.remote.dto.ComprehensiveReportDto
import com.developer_rahul.meetmind_ai.feature.meetings.data.remote.dto.MeetingReportSummaryDto
import com.developer_rahul.meetmind_ai.feature.meetings.domain.model.Meeting
import com.developer_rahul.meetmind_ai.feature.meetings.domain.model.Participant

interface MeetingRepository {
    suspend fun getAllMeetings(): NetworkResult<List<Meeting>>
    suspend fun createMeeting(title: String, description: String, scheduledAt: String, invitedEmails: List<String>? = null): NetworkResult<Meeting>
    suspend fun getMeeting(meetingId: Long): NetworkResult<Meeting>
    suspend fun getMeetingByCode(code: String): NetworkResult<Meeting>
    suspend fun deleteMeeting(meetingId: Long): NetworkResult<Unit>
    suspend fun startMeeting(meetingId: Long): NetworkResult<Meeting>
    suspend fun endMeeting(meetingId: Long): NetworkResult<Meeting>
    suspend fun getParticipants(meetingId: Long): NetworkResult<List<Participant>>
    suspend fun joinMeeting(meetingId: Long): NetworkResult<Participant>
    suspend fun leaveMeeting(meetingId: Long): NetworkResult<Participant>
    suspend fun inviteParticipant(meetingId: Long, email: String): NetworkResult<Participant>
    suspend fun batchInviteParticipants(meetingId: Long, emails: List<String>): NetworkResult<BatchInviteResponseDto>

    suspend fun getAllMeetingReports(): NetworkResult<List<MeetingReportSummaryDto>>
    suspend fun getComprehensiveReport(meetingId: Long): NetworkResult<ComprehensiveReportDto>
    suspend fun getComprehensiveReport(meetingId: String): NetworkResult<ComprehensiveReportDto>
    suspend fun getMediaToken(meetingId: Long): NetworkResult<com.developer_rahul.meetmind_ai.feature.meetings.data.remote.dto.MediaTokenResponseDto>

    suspend fun lockMeeting(meetingId: Long, locked: Boolean): NetworkResult<Meeting>
    suspend fun removeParticipant(meetingId: Long, userId: Long): NetworkResult<Unit>
    suspend fun updateParticipantRole(meetingId: Long, userId: Long, role: String): NetworkResult<Participant>

    suspend fun getMyInvitations(): NetworkResult<List<com.developer_rahul.meetmind_ai.feature.meetings.domain.model.Invitation>>
    suspend fun getInvitationByCode(code: String): NetworkResult<com.developer_rahul.meetmind_ai.feature.meetings.domain.model.Invitation>
    suspend fun acceptInvitation(meetingId: Long): NetworkResult<com.developer_rahul.meetmind_ai.feature.meetings.domain.model.Invitation>
    suspend fun declineInvitation(meetingId: Long): NetworkResult<com.developer_rahul.meetmind_ai.feature.meetings.domain.model.Invitation>
    suspend fun acceptInvitationByCode(code: String): NetworkResult<com.developer_rahul.meetmind_ai.feature.meetings.domain.model.Invitation>
}

