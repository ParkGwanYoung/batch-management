package com.batchmanager.batch.repository;

import com.batchmanager.batch.domain.BatchExecution;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.time.LocalDateTime;

public interface BatchExecutionRepository
        extends JpaRepository<BatchExecution, Long> {

    @Query(
            value = """
                    SELECT e
                    FROM BatchExecution e
                    JOIN FETCH e.batchJob
                    WHERE e.batchJob.id = :batchJobId
                    """,
            countQuery = """
                    SELECT COUNT(e)
                    FROM BatchExecution e
                    WHERE e.batchJob.id = :batchJobId
                    """
    )
    Page<BatchExecution> findExecutions(
            @Param("batchJobId") Long batchJobId,
            Pageable pageable
    );

    Page<BatchExecution> findByBatchJobIdAndStatus(
            Long batchJobId,
            BatchExecution.ExecutionStatus status,
            Pageable pageable
    );

    @Query("""
            SELECT e
            FROM BatchExecution e
            JOIN FETCH e.batchJob
            WHERE e.id = :id
            """)
    Optional<BatchExecution> findByIdWithBatchJob(
            @Param("id") Long id
    );

    @Query("""
            SELECT e.batchJob.id
            FROM BatchExecution e
            WHERE e.id = :executionId
            """)
    Optional<Long> findBatchJobIdByExecutionId(
            @Param("executionId") Long executionId
    );

    Optional<BatchExecution>
    findTopByBatchJobIdAndTriggerTypeOrderByStartTimeDesc(
            Long batchJobId,
            String triggerType
    );

    boolean existsByBatchJobIdAndStatus(
            Long batchJobId,
            BatchExecution.ExecutionStatus status
    );

    List<BatchExecution> findByBatchJobIdInAndStartTimeGreaterThanEqualAndStartTimeLessThan(
            List<Long> batchJobIds,
            LocalDateTime from,
            LocalDateTime to
    );

    List<BatchExecution> findByBatchJobIdInAndStatus(
            List<Long> batchJobIds,
            BatchExecution.ExecutionStatus status
    );

    List<BatchExecution> findTop20ByBatchJobIdAndStartTimeAfterOrderByStartTimeDesc(
            Long batchJobId,
            LocalDateTime after
    );

    @Query("""
            SELECT e.status, COUNT(e.id)
            FROM BatchExecution e
            GROUP BY e.status
            """)
    List<Object[]> countGroupByStatus();
}
