package com.batchmanager.batch.repository;

import com.batchmanager.batch.domain.ScheduleAuditResult;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ScheduleAuditResultRepository extends JpaRepository<ScheduleAuditResult, Long> {
    Optional<ScheduleAuditResult> findTopByOrderByCheckedAtDesc();

}
