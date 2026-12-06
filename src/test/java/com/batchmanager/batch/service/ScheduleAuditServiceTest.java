package com.batchmanager.batch.service;

import com.batchmanager.batch.domain.BatchExecution;
import com.batchmanager.batch.domain.BatchJob;
import com.batchmanager.batch.domain.ScheduleAuditResult;
import com.batchmanager.batch.dto.ScheduleAuditFinding;
import com.batchmanager.batch.repository.BatchExecutionRepository;
import com.batchmanager.batch.repository.BatchJobRepository;
import com.batchmanager.batch.repository.ScheduleAuditResultRepository;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ScheduleAuditServiceTest {

    private final BatchJobRepository jobs = mock(BatchJobRepository.class);
    private final BatchExecutionRepository executions = mock(BatchExecutionRepository.class);
    private final ScheduleAuditResultRepository results = mock(ScheduleAuditResultRepository.class);
    private final ScheduleAuditAgent agent = mock(ScheduleAuditAgent.class);
    private ScheduleAuditService service;
    private BatchJob job;
    private final LocalDateTime today = LocalDateTime.of(2026, 12, 6, 10, 5, 30);

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-06T01:05:30Z"), ZoneId.of("Asia/Seoul"));
        service = new ScheduleAuditService(jobs, executions, results, agent,
                new ObjectMapper(), "Asia/Seoul", 120, clock);
        job = new BatchJob();
        job.setId(7L);
        job.setName("Daily job");
        job.setCronExpression("0 0 8,9 * * *");
        job.setIsActive(true);
        job.setCreateDt(today.minusDays(3));
        job.setAuditDt(today.minusDays(1));
        when(jobs.findAll()).thenReturn(List.of(job));
        when(results.save(any(ScheduleAuditResult.class))).thenAnswer(invocation -> {
            ScheduleAuditResult saved = invocation.getArgument(0);
            saved.setId(42L);
            return saved;
        });
        when(agent.investigate(any())).thenReturn(new ScheduleAuditAgent.AgentResult(
                false, "OPENAI_API_KEY가 설정되지 않았습니다.", null, List.of()));
    }

    @Test
    void twoSuccessfulSlotsAreNormalAndDoNotCallAgent() {
        when(executions.findByBatchJobIdInAndStartTimeGreaterThanEqualAndStartTimeLessThan(
                any(), any(), any())).thenReturn(List.of(
                execution(1, "SCHEDULE", BatchExecution.ExecutionStatus.SUCCESS,
                        at(8, 0), at(8, 0), at(8, 1)),
                execution(2, "SCHEDULE", BatchExecution.ExecutionStatus.SUCCESS,
                        at(9, 0), at(9, 0), at(9, 1))));

        var result = service.runManual();

        assertEquals(2, result.checkedCount());
        assertEquals(2, result.normalCount());
        assertTrue(result.findings().stream().allMatch(f -> f.classification().equals("NORMAL")));
        verifyNoInteractions(agent);
    }

    @Test
    void manualSuccessAfterMissingSlotDoesNotRepairTheReservation() {
        when(executions.findByBatchJobIdInAndStartTimeGreaterThanEqualAndStartTimeLessThan(
                any(), any(), any())).thenReturn(List.of(
                execution(2, "SCHEDULE", BatchExecution.ExecutionStatus.SUCCESS,
                        at(9, 0), at(9, 0), at(9, 1)),
                execution(3, "MANUAL", BatchExecution.ExecutionStatus.SUCCESS,
                        null, at(10, 0), at(10, 1))));
        when(agent.investigate(any())).thenReturn(new ScheduleAuditAgent.AgentResult(
                true, "", "후속 실행 조회 완료", List.of(new ScheduleAuditAgent.ToolObservation(
                7L, "find_runs_after", at(8, 0),
                "[{\"executionId\":3,\"triggerType\":\"MANUAL\",\"status\":\"SUCCESS\",\"startTime\":\"2026-12-06T10:00\"}]"))));

        var result = service.runManual();
        var missed = result.findings().stream()
                .filter(f -> at(8, 0).equals(f.scheduledTime())).findFirst().orElseThrow();

        assertEquals("MISSING", missed.classification());
        assertTrue(missed.evidence().stream().anyMatch(value -> value.contains("\"executionId\":3")));
        assertEquals(1, result.normalCount());
    }

    @Test
    void failedScheduledRunAndUnstartedSlotNeedAttention() {
        when(executions.findByBatchJobIdInAndStartTimeGreaterThanEqualAndStartTimeLessThan(
                any(), any(), any())).thenReturn(List.of(execution(11, "SCHEDULE",
                BatchExecution.ExecutionStatus.FAILED, at(8, 0), at(8, 0), at(8, 1))));

        var result = service.runManual();

        assertTrue(result.findings().stream().anyMatch(f -> f.classification().equals("NEEDS_ATTENTION")));
        assertTrue(result.findings().stream().anyMatch(f -> f.classification().equals("MISSING")));
        assertEquals("NOT_PERFORMED", result.aiStatus());
        assertNotNull(result.aiReason());
    }

    @Test
    void legacyOccurrenceIsIndeterminateAndRunningOccurrenceIsNotMissing() {
        when(executions.findByBatchJobIdInAndStartTimeGreaterThanEqualAndStartTimeLessThan(
                any(), any(), any())).thenReturn(List.of(
                execution(20, "SCHEDULE", BatchExecution.ExecutionStatus.SUCCESS,
                        null, at(8, 0), at(8, 1)),
                execution(21, "SCHEDULE", BatchExecution.ExecutionStatus.RUNNING,
                        at(9, 0), at(9, 0), null)));

        var result = service.runManual();

        assertTrue(result.findings().stream().anyMatch(f -> f.classification().equals("INDETERMINATE")));
        assertTrue(result.findings().stream().anyMatch(f -> f.classification().equals("IN_PROGRESS")));
        assertFalse(result.findings().stream().anyMatch(f -> f.classification().equals("MISSING")));
    }

    @Test
    void futureReservationIsExcludedAndAutomaticPathPersistsResult() {
        job.setCronExpression("0 10 10 * * *");
        when(executions.findByBatchJobIdInAndStartTimeGreaterThanEqualAndStartTimeLessThan(
                any(), any(), any())).thenReturn(List.of());

        service.runDaily();

        var saved = org.mockito.ArgumentCaptor.forClass(ScheduleAuditResult.class);
        verify(results).save(saved.capture());
        assertEquals("AUTO", saved.getValue().getTriggerSource());
        assertEquals(0, saved.getValue().getCheckedCount());
        assertEquals(0, saved.getValue().getNormalCount());
        verifyNoInteractions(agent);
    }

    @Test
    void missingApiKeyReturnsReasonWithoutCallingOpenAi() {
        ScheduleAuditAgent unconfiguredAgent = new ScheduleAuditAgent(
                executions, new ObjectMapper(), "openai", "", "gpt-6.2-sol",
                "http://127.0.0.1:11434", "qwen3:1.7b", 240);

        var finding = new ScheduleAuditFinding(1L, "Daily job", at(8, 0),
                "MISSING", "No scheduled execution", List.of());
        var result = unconfiguredAgent.investigate(List.of(finding));

        assertFalse(result.completed());
        assertTrue(result.reason().contains("OPENAI_API_KEY"));
        verifyNoInteractions(executions);
    }

    @Test
    void changedCronLeavesPastConfigurationIndeterminate() {
        job.setAuditDt(at(8, 30));
        when(executions.findByBatchJobIdInAndStartTimeGreaterThanEqualAndStartTimeLessThan(
                any(), any(), any())).thenReturn(List.of());

        var result = service.runManual();

        assertTrue(result.findings().stream().anyMatch(f -> f.classification().equals("INDETERMINATE")
                && f.scheduledTime() == null));
        assertFalse(result.findings().stream().anyMatch(f -> at(8, 0).equals(f.scheduledTime())));
        assertTrue(result.findings().stream().anyMatch(f -> at(9, 0).equals(f.scheduledTime())
                && f.classification().equals("MISSING")));
        assertEquals(1, result.checkedCount());
    }

    private BatchExecution execution(long id, String trigger, BatchExecution.ExecutionStatus status,
                                     LocalDateTime scheduled, LocalDateTime start, LocalDateTime end) {
        BatchExecution execution = new BatchExecution();
        execution.setId(id);
        execution.setBatchJob(job);
        execution.setTriggerType(trigger);
        execution.setStatus(status);
        execution.setScheduledTime(scheduled);
        execution.setStartTime(start);
        execution.setEndTime(end);
        return execution;
    }

    private LocalDateTime at(int hour, int minute) {
        return LocalDateTime.of(2026, 12, 6, hour, minute);
    }
}
