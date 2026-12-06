package com.batchmanager.batch.dto;

import java.time.LocalDateTime;
import java.util.List;

public record ScheduleAuditResponse(
        Long id,
        LocalDateTime checkedAt,
        String triggerSource,
        int checkedCount,
        int normalCount,
        String aiStatus,
        String aiReason,
        List<ScheduleAuditFinding> findings
) {
}
