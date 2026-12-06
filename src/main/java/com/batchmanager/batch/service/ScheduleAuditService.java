package com.batchmanager.batch.service;

import com.batchmanager.batch.domain.BatchExecution;
import com.batchmanager.batch.domain.BatchJob;
import com.batchmanager.batch.domain.ScheduleAuditResult;
import com.batchmanager.batch.dto.ScheduleAuditFinding;
import com.batchmanager.batch.dto.ScheduleAuditResponse;
import com.batchmanager.batch.repository.BatchExecutionRepository;
import com.batchmanager.batch.repository.BatchJobRepository;
import com.batchmanager.batch.repository.ScheduleAuditResultRepository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

@Slf4j
@Service
public class ScheduleAuditService {

    private static final String NORMAL = "NORMAL";
    private final BatchJobRepository jobRepository;
    private final BatchExecutionRepository executionRepository;
    private final ScheduleAuditResultRepository auditRepository;
    private final ScheduleAuditAgent agent;
    private final ObjectMapper objectMapper;
    private final ZoneId zone;
    private final long graceSeconds;
    private final Clock clock;
    private final ReentrantLock runLock = new ReentrantLock();

    @Autowired
    public ScheduleAuditService(
            BatchJobRepository jobRepository,
            BatchExecutionRepository executionRepository,
            ScheduleAuditResultRepository auditRepository,
            ScheduleAuditAgent agent,
            ObjectMapper objectMapper,
            @Value("${app.audit.grace-period-seconds:120}") long graceSeconds
    ) {
        this.jobRepository = jobRepository;
        this.executionRepository = executionRepository;
        this.auditRepository = auditRepository;
        this.agent = agent;
        this.objectMapper = objectMapper;
        this.zone = ZoneId.of("Asia/Seoul");
        this.graceSeconds = graceSeconds;
        this.clock = Clock.system(this.zone);
    }

    ScheduleAuditService(BatchJobRepository jobRepository,
                         BatchExecutionRepository executionRepository,
                         ScheduleAuditResultRepository auditRepository,
                         ScheduleAuditAgent agent,
                         ObjectMapper objectMapper,
                         String zone,
                         long graceSeconds,
                         Clock clock) {
        this.jobRepository = jobRepository;
        this.executionRepository = executionRepository;
        this.auditRepository = auditRepository;
        this.agent = agent;
        this.objectMapper = objectMapper;
        this.zone = ZoneId.of(zone);
        this.graceSeconds = graceSeconds;
        this.clock = clock;
    }

    public ScheduleAuditResponse runManual() {
        return run("MANUAL");
    }

    @Scheduled(cron = "${app.audit.cron:0 10 9 * * *}", zone = "${app.audit.zone:Asia/Seoul}")
    public void runDaily() {
        run("AUTO");
    }

    public ScheduleAuditResponse getLatest() {
        return auditRepository.findTopByOrderByCheckedAtDesc()
                .map(this::toResponse)
                .orElse(null);
    }

    private ScheduleAuditResponse run(String source) {
        if (!runLock.tryLock()) {
            log.info("Schedule audit already running; waiting for its saved result");
            runLock.lock();
            try {
                return getLatest();
            } finally {
                runLock.unlock();
            }
        }
        try {
            return performRun(source);
        } finally {
            runLock.unlock();
        }
    }

    private ScheduleAuditResponse performRun(String source) {
        LocalDateTime checkedAt = LocalDateTime.now(clock);
        LocalDate today = checkedAt.toLocalDate();

        List<BatchJob> jobs = jobRepository.findAll().stream()
                .filter(job -> Boolean.TRUE.equals(job.getIsActive())
                        || job.getAuditDt() != null && job.getAuditDt().toLocalDate().equals(today))
                .toList();
        List<Long> jobIds = jobs.stream().map(BatchJob::getId).toList();
        LocalDateTime midnight = today.atStartOfDay();
        List<BatchExecution> executions = jobIds.isEmpty() ? List.of()
                : executionRepository.findByBatchJobIdInAndStartTimeGreaterThanEqualAndStartTimeLessThan(
                        jobIds, midnight, checkedAt.plusNanos(1));
        if (!jobIds.isEmpty()) {
            Set<Long> seenExecutionIds = new HashSet<>();
            executions.forEach(execution -> seenExecutionIds.add(execution.getId()));
            List<BatchExecution> running = executionRepository.findByBatchJobIdInAndStatus(
                    jobIds, BatchExecution.ExecutionStatus.RUNNING);
            List<BatchExecution> combined = new ArrayList<>(executions);
            running.stream().filter(execution -> seenExecutionIds.add(execution.getId()))
                    .forEach(combined::add);
            executions = combined;
        }

        List<ScheduleAuditFinding> findings = new ArrayList<>();
        LocalDateTime eligibleUntil = checkedAt.minusSeconds(graceSeconds);
        for (BatchJob job : jobs) {
            inspectJob(job, midnight, checkedAt, eligibleUntil, executions, findings);
        }

        int checkedCount = (int) findings.stream()
                .filter(finding -> finding.scheduledTime() != null).count();
        int normalCount = (int) findings.stream()
                .filter(f -> NORMAL.equals(f.classification())).count();
        String aiStatus = "NOT_NEEDED";
        String aiReason = null;
        if (findings.stream().anyMatch(f -> Set.of("MISSING", "NEEDS_ATTENTION", "INDETERMINATE")
                .contains(f.classification()))) {
            ScheduleAuditAgent.AgentResult result = agent.investigate(
                    findings.stream().filter(f -> Set.of("MISSING", "NEEDS_ATTENTION", "INDETERMINATE")
                            .contains(f.classification())).toList());
            if (result.completed()) {
                aiStatus = "COMPLETED";
                findings = addAgentNotes(findings, result.notes(), result.observations());
            } else {
                aiStatus = "NOT_PERFORMED";
                aiReason = result.reason();
            }
        }

        ScheduleAuditResult entity = new ScheduleAuditResult();
        entity.setAuditDay(today);
        entity.setCheckedAt(checkedAt);
        entity.setTriggerSource(source);
        entity.setCheckedCount(checkedCount);
        entity.setNormalCount(normalCount);
        entity.setAiStatus(aiStatus);
        entity.setAiReason(aiReason);
        try {
            entity.setFindingsJson(objectMapper.writeValueAsString(findings));
        } catch (Exception e) {
            throw new IllegalStateException("점검 결과 직렬화 실패", e);
        }
        ScheduleAuditResponse saved = toResponse(auditRepository.save(entity));
        log.info("Schedule audit saved: source={}, checked={}, normal={}, findings={}, aiStatus={}",
                source, checkedCount, normalCount, findings.size(), aiStatus);
        return saved;
    }

    private void inspectJob(BatchJob job, LocalDateTime from, LocalDateTime until,
                            LocalDateTime eligibleUntil,
                            List<BatchExecution> executions,
                            List<ScheduleAuditFinding> findings) {
        try {
            CronExpression cron = CronExpression.parse(job.getCronExpression());
            LocalDateTime scheduleChangedAt = job.getAuditDt() != null && job.getCreateDt() != null
                    && job.getAuditDt().isAfter(job.getCreateDt().plusSeconds(1)) ? job.getAuditDt() : null;
            LocalDateTime cursor = from.minusSeconds(1);
            Set<Long> usedLegacyExecutionIds = new HashSet<>();
            List<BatchExecution> jobExecutions = executions.stream()
                    .filter(e -> e.getBatchJob().getId().equals(job.getId()))
                    .filter(e -> "SCHEDULE".equals(e.getTriggerType()))
                    .toList();

            if (scheduleChangedAt != null && scheduleChangedAt.toLocalDate().equals(from.toLocalDate())
                    && !Boolean.TRUE.equals(job.getIsActive())) {
                addKnownScheduledExecutions(job, jobExecutions, from, until, findings);
                findings.add(finding(job, null, "INDETERMINATE",
                        "오늘 예약이 비활성화되었으나 활성 상태 변경 이력이 없어 비활성화 전 회차 수와 시각을 확정할 수 없습니다.",
                        List.of("auditTime=" + scheduleChangedAt)));
                return;
            }

            if (scheduleChangedAt != null && scheduleChangedAt.toLocalDate().equals(from.toLocalDate())) {
                addKnownScheduledExecutions(job, jobExecutions, from, scheduleChangedAt, findings);
                findings.add(finding(job, null, "INDETERMINATE",
                        "오늘 Cron이 변경되기 전 예약 표현식이 저장되어 있지 않아 변경 전 회차 수와 시각을 판별할 수 없습니다.",
                        List.of("cronChangedAt=" + scheduleChangedAt)));
                cursor = scheduleChangedAt;
            }
            if (job.getCreateDt() != null && job.getCreateDt().isAfter(cursor)) {
                cursor = job.getCreateDt();
            }
            while (true) {
                var next = cron.next(cursor.atZone(zone));
                if (next == null || next.toLocalDate().isAfter(from.toLocalDate())
                        || next.toLocalDateTime().isAfter(until)) {
                    break;
                }
                LocalDateTime slot = next.toLocalDateTime();
                cursor = slot;
                if (slot.isAfter(eligibleUntil)) {
                    findings.add(finding(job, slot, "IN_PROGRESS",
                            "예약 시각 직후의 스케줄러 폴링 유예 시간입니다. 누락으로 판정하지 않습니다.", List.of()));
                    continue;
                }
                if (job.getCreateDt() != null && slot.isBefore(job.getCreateDt())) {
                    continue;
                }
                List<BatchExecution> exact = jobExecutions.stream()
                        .filter(e -> slot.equals(e.getScheduledTime())).toList();
                if (!exact.isEmpty()) {
                    BatchExecution execution = exact.stream()
                            .max(Comparator.comparing(BatchExecution::getStartTime,
                                    Comparator.nullsFirst(Comparator.naturalOrder()))).orElseThrow();
                    String state = execution.getStatus().name();
                    String classification = switch (state) {
                        case "SUCCESS" -> NORMAL;
                        case "RUNNING", "WAITING" -> "IN_PROGRESS";
                        default -> "NEEDS_ATTENTION";
                    };
                    findings.add(finding(job, slot, classification,
                            "예약 회차와 연결된 실행 이력입니다.", List.of(executionEvidence(execution))));
                    continue;
                }
                if (scheduleChangedAt != null && slot.isBefore(scheduleChangedAt)) {
                    findings.add(finding(job, slot, "INDETERMINATE",
                            "오늘 중 예약 설정 변경 전 회차라 현재 Cron으로 과거 설정을 확정할 수 없습니다.", List.of()));
                    continue;
                }
                List<BatchExecution> legacy = jobExecutions.stream()
                        .filter(e -> e.getScheduledTime() == null)
                        .filter(e -> e.getStartTime() != null
                                && Math.abs(Duration.between(e.getStartTime(), slot).getSeconds()) <= graceSeconds)
                        .filter(e -> !usedLegacyExecutionIds.contains(e.getId())).toList();
                if (legacy.size() == 1) {
                    BatchExecution execution = legacy.get(0);
                    usedLegacyExecutionIds.add(execution.getId());
                    String classification = "SUCCESS".equals(execution.getStatus().name())
                            ? "INDETERMINATE" : "NEEDS_ATTENTION";
                    findings.add(finding(job, slot, classification,
                            "과거 이력에 예약 회차 필드가 없어 실제 시작 시각만으로 연결했습니다.",
                            List.of(executionEvidence(execution))));
                } else if (executions.stream().anyMatch(e -> e.getBatchJob().getId().equals(job.getId())
                        && e.getStatus() == BatchExecution.ExecutionStatus.RUNNING)) {
                    findings.add(finding(job, slot, "INDETERMINATE",
                            "현재 진행 중인 실행이 있으나 이 예약 회차와 연결할 수 없어 누락 여부를 확정하지 않습니다.",
                            jobExecutions.stream().filter(e -> e.getStatus() == BatchExecution.ExecutionStatus.RUNNING)
                                    .map(this::executionEvidence).toList()));
                } else if (legacy.size() > 1) {
                    findings.add(finding(job, slot, "INDETERMINATE",
                            "기존 실행 이력이 여러 회차와 대응될 수 있어 판별할 수 없습니다.", List.of()));
                } else {
                    findings.add(finding(job, slot, "MISSING",
                            "예정 회차에 연결된 예약 실행 이력이 없습니다. 이후 실행 여부는 후속 조회가 필요합니다.", List.of()));
                }
            }
        } catch (IllegalArgumentException e) {
            findings.add(finding(job, null, "INDETERMINATE",
                    "현재 Cron 표현식을 해석할 수 없어 오늘 회차를 계산하지 못했습니다.", List.of()));
        }
    }

    private void addKnownScheduledExecutions(BatchJob job, List<BatchExecution> executions,
                                             LocalDateTime from, LocalDateTime until,
                                             List<ScheduleAuditFinding> findings) {
        executions.stream()
                .filter(execution -> execution.getScheduledTime() != null
                        && !execution.getScheduledTime().isBefore(from)
                        && execution.getScheduledTime().isBefore(until))
                .forEach(execution -> {
                    String classification = switch (execution.getStatus()) {
                        case SUCCESS -> NORMAL;
                        case RUNNING, WAITING -> "IN_PROGRESS";
                        case FAILED -> "NEEDS_ATTENTION";
                    };
                    findings.add(finding(job, execution.getScheduledTime(), classification,
                            "이전 예약 회차 값이 저장된 이력의 실행 상태입니다.",
                            List.of(executionEvidence(execution))));
                });
    }

    private List<ScheduleAuditFinding> addAgentNotes(List<ScheduleAuditFinding> findings, String notes,
                                                      List<ScheduleAuditAgent.ToolObservation> observations) {
        return findings.stream().map(f -> {
            if (NORMAL.equals(f.classification())) return f;
            List<String> evidence = new ArrayList<>(f.evidence());
            for (ScheduleAuditAgent.ToolObservation observation : observations) {
                if (observation.batchJobId() == f.batchJobId()
                        && (observation.queryAfter() == null || f.scheduledTime() == null
                        || !f.scheduledTime().isAfter(observation.queryAfter()))) {
                    evidence.add("후속 실행 조회 결과: " + observation.result());
                }
            }
            if (notes != null && !notes.isBlank()) evidence.add("AI 후속 점검 요약: " + notes);
            return new ScheduleAuditFinding(f.batchJobId(), f.batchJobName(), f.scheduledTime(),
                    f.classification(), f.reason(), evidence);
        }).toList();
    }

    private ScheduleAuditFinding finding(BatchJob job, LocalDateTime slot, String classification,
                                         String reason, List<String> evidence) {
        return new ScheduleAuditFinding(job.getId(), job.getName(), slot, classification, reason, evidence);
    }

    private String executionEvidence(BatchExecution e) {
        return "executionId=" + e.getId() + ", triggerType=" + e.getTriggerType()
                + ", status=" + e.getStatus() + ", startTime=" + e.getStartTime()
                + ", endTime=" + e.getEndTime();
    }

    private ScheduleAuditResponse toResponse(ScheduleAuditResult entity) {
        try {
            List<ScheduleAuditFinding> findings = entity.getFindingsJson() == null ? List.of()
                    : objectMapper.readValue(entity.getFindingsJson(),
                    new TypeReference<>() { });
            return new ScheduleAuditResponse(entity.getId(), entity.getCheckedAt(), entity.getTriggerSource(),
                    entity.getCheckedCount(), entity.getNormalCount(), entity.getAiStatus(),
                    entity.getAiReason(), findings);
        } catch (Exception e) {
            throw new IllegalStateException("저장된 점검 결과를 읽지 못했습니다.", e);
        }
    }
}
