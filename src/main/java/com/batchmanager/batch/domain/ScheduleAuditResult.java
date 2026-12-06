package com.batchmanager.batch.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "schedule_audit_result")
@Getter
@Setter
@NoArgsConstructor
public class ScheduleAuditResult {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "audit_day", nullable = false)
    private LocalDate auditDay;

    @Column(name = "checked_at", nullable = false)
    private LocalDateTime checkedAt;

    @Column(name = "trigger_source", nullable = false, length = 10)
    private String triggerSource;

    @Column(name = "checked_count", nullable = false)
    private int checkedCount;

    @Column(name = "normal_count", nullable = false)
    private int normalCount;

    @Column(name = "ai_status", nullable = false, length = 30)
    private String aiStatus;

    @Column(name = "ai_reason", length = 500)
    private String aiReason;

    @Column(name = "findings_json", columnDefinition = "LONGTEXT")
    private String findingsJson;
}
