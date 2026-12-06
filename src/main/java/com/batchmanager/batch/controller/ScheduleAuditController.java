package com.batchmanager.batch.controller;

import com.batchmanager.batch.dto.ScheduleAuditResponse;
import com.batchmanager.batch.service.ScheduleAuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/schedule-audits")
@RequiredArgsConstructor
public class ScheduleAuditController {

    private final ScheduleAuditService auditService;

    @PostMapping
    public ScheduleAuditResponse run() {
        return auditService.runManual();
    }

    @GetMapping("/latest")
    public ResponseEntity<ScheduleAuditResponse> latest() {
        ScheduleAuditResponse result = auditService.getLatest();
        return result == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(result);
    }
}
