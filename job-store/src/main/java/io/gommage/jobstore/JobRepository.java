package io.gommage.jobstore;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every status change is one UPDATE that names the status it expects. If the job has moved on, it
 * changes no rows and returns 0, and the caller backs off. That keeps a job from running twice and
 * a final status from being overwritten, with several workers and a queue that may deliver a job
 * more than once.
 */
public interface JobRepository extends JpaRepository<Job, UUID> {

    /** Empty for another account's job, as for one that does not exist. */
    Optional<Job> findByIdAndAccountId(UUID id, UUID accountId);

    Page<ListedJob> findByAccountId(UUID accountId, Pageable pageable);

    Page<ListedJob> findByAccountIdAndStatus(UUID accountId, JobStatus status, Pageable pageable);

    @Query("select j.id from Job j where j.status in (QUEUED, RUNNING)")
    List<UUID> findUnfinishedIds();

    @Query("select j.id from Job j where j.status = RUNNING and j.workerId = :workerId")
    List<UUID> findRunningIdsOfWorker(String workerId);

    @Query("select j.id from Job j where j.id in :ids and j.finishedAt < :before")
    List<UUID> findIdsFinishedBefore(Collection<UUID> ids, Instant before);

    /**
     * Only jobs claimed before seenBefore: a worker whose first registration failed retries at its
     * next heartbeat, and its first jobs must not count as lost in the meantime.
     */
    @Query("""
            select j.id as id, j.workerId as workerId
            from Job j
            where j.status = RUNNING and j.startedAt < :seenBefore
              and not exists (select 1 from Worker w where w.id = j.workerId and w.lastSeenAt >= :seenBefore)
            """)
    List<LostJob> findLostRunning(Instant seenBefore);

    @Modifying
    @Transactional
    @Query("""
            update Job j
            set j.status = RUNNING, j.workerId = :workerId, j.attempt = j.attempt + 1, j.startedAt = :now
            where j.id = :id and j.status = QUEUED
            """)
    int claim(UUID id, String workerId, Instant now);

    @Modifying
    @Transactional
    @Query("""
            update Job j
            set j.status = :status, j.failureReason = :failureReason, j.exitCode = :exitCode,
                j.stdout = :stdout, j.stderr = :stderr, j.outputTruncated = :outputTruncated,
                j.durationMs = :durationMs, j.finishedAt = :now
            where j.id = :id and j.status = RUNNING and j.workerId = :workerId
            """)
    int finish(
            UUID id,
            String workerId,
            JobStatus status,
            FailureReason failureReason,
            Integer exitCode,
            String stdout,
            String stderr,
            boolean outputTruncated,
            Long durationMs,
            Instant now);

    /** A RUNNING job is stopped separately. Its result is dropped: {@link #finish} only writes to RUNNING. */
    @Modifying
    @Transactional
    @Query("""
            update Job j
            set j.status = CANCELLED, j.finishedAt = :now
            where j.id = :id and j.status in (QUEUED, RUNNING)
            """)
    int cancel(UUID id, Instant now);

    /** Called by the worker when it starts again, and by the API when the worker has gone silent. */
    @Modifying
    @Transactional
    @Query("""
            update Job j
            set j.status = FAILED, j.failureReason = WORKER_LOST, j.finishedAt = :now
            where j.id = :id and j.status = RUNNING and j.workerId = :workerId
            """)
    int failAsLost(UUID id, String workerId, Instant now);
}
