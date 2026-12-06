package com.batchmanager.batch.dto;

import java.time.LocalDateTime;
import java.util.List;

public record ScheduleAuditFinding(
        Long batchJobId,
        String batchJobName,
        LocalDateTime scheduledTime,
        String classification,
        String reason,
        List<String> evidence
) {
}
