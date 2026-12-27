package com.meetmind.meetmind_backend.intelligence;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface MeetingSummaryRepository extends JpaRepository<MeetingSummary, Long> {

    Optional<MeetingSummary> findByMeetingId(Long meetingId);

    /**
     * A meeting can end up with more than one summary row (one keyed by transcript, one by
     * meeting). {@link #findByMeetingId} then throws IncorrectResultSizeDataAccessException, which
     * turned every summary read into an HTTP 400, so read paths use the newest row instead.
     */
    Optional<MeetingSummary> findFirstByMeetingIdOrderByIdDesc(Long meetingId);

    Optional<MeetingSummary> findByTranscriptId(Long transcriptId);

    boolean existsByMeetingId(Long meetingId);
}
