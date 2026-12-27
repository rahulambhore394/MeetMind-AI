package com.meetmind.meetmind_backend.transcription;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface TranscriptRepository extends JpaRepository<MeetingTranscript, Long> {

    List<MeetingTranscript> findByMeetingId(Long meetingId);

    Optional<MeetingTranscript> findByRecordingId(Long recordingId);

    boolean existsByRecordingId(Long recordingId);

    /**
     * Marks a transcript FAILED unless it has already been COMPLETED.
     *
     * <p>Transcription can be kicked off twice for the same recording (an explicit
     * {@code POST /transcripts/trigger} plus the asynchronous pipeline). The duplicate may fail
     * transiently after the first attempt already succeeded, so the downgrade is guarded in the
     * database instead of in application memory, where the two transactions cannot see each other.
     *
     * @return 1 when the transcript was downgraded, 0 when it was already COMPLETED
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update MeetingTranscript t set t.status = :failedStatus, t.errorMessage = :reason, "
            + "t.completedAt = :completedAt where t.id = :id and t.status <> :completedStatus")
    int markFailedUnlessCompleted(@Param("id") Long id,
                                  @Param("reason") String reason,
                                  @Param("completedAt") LocalDateTime completedAt,
                                  @Param("failedStatus") TranscriptionStatus failedStatus,
                                  @Param("completedStatus") TranscriptionStatus completedStatus);
}
