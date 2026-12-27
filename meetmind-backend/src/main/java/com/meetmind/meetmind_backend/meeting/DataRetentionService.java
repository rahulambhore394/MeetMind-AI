package com.meetmind.meetmind_backend.meeting;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Scheduled retention cleanup for ended meetings when {@code meetmind.retention.enabled=true}.
 * Database ON DELETE CASCADE constraints (V3, V9) remove child transcripts, segments,
 * translations, chat messages, summaries, action items, AI representatives, and recordings.
 */
@Service
@ConditionalOnProperty(name = "meetmind.retention.enabled", havingValue = "true")
public class DataRetentionService {

    private static final Logger log = LoggerFactory.getLogger(DataRetentionService.class);

    private final MeetingRepository meetingRepository;

    @Value("${meetmind.retention.days:90}")
    private int retentionDays;

    public DataRetentionService(MeetingRepository meetingRepository) {
        this.meetingRepository = meetingRepository;
    }

    @Scheduled(cron = "${meetmind.retention.cron:0 0 3 * * *}")
    @Transactional
    public int purgeExpiredEndedMeetings() {
        int safeDays = Math.max(1, retentionDays);
        LocalDateTime cutoff = LocalDateTime.now().minusDays(safeDays);
        List<Meeting> expired = meetingRepository.findByStatusAndEndedAtBefore(MeetingStatus.ENDED, cutoff);
        if (expired.isEmpty()) {
            return 0;
        }
        meetingRepository.deleteAll(expired);
        log.info("DataRetentionService: Purged {} ended meetings older than {} days (cutoff={})",
                expired.size(), safeDays, cutoff);
        return expired.size();
    }
}
