package io.gommage.jobstore;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every status change is one UPDATE that names the status it expects to find. If the job is no
 * longer in that status, the update changes no rows and returns 0, and the caller backs off. That
 * is what keeps a job from running twice and a final status from being overwritten, even with
 * several workers and a queue that can deliver a job more than once.
 */
public interface JobRepository extends JpaRepository<Job, UUID> {

    Page<Job> findByStatus(JobStatus status, Pageable pageable);

    /** The ids of the jobs that are QUEUED or RUNNING. */
    @Query("select j.id from Job j where j.status in (QUEUED, RUNNING)")
    List<UUID> findUnfinishedIds();

    /** The ids of the jobs the given worker claimed and has not finished. */
    @Query("select j.id from Job j where j.status = RUNNING and j.workerId = :workerId")
    List<UUID> findRunningIdsOfWorker(String workerId);

    /** Of the given jobs, the ids of those that reached a final status before the given moment. */
    @Query("select j.id from Job j where j.id in :ids and j.finishedAt < :before")
    List<UUID> findIdsFinishedBefore(Collection<UUID> ids, Instant before);

    /**
     * The RUNNING jobs whose worker counts as gone: it has sent no heartbeat since the given
     * moment, or has no row in the workers table at all.
     *
     * <p>Only jobs claimed before that moment too. A worker writes its row before it takes any
     * job, but when that write fails it only tries again at its next heartbeat, and its first
     * jobs must not count as lost in the meantime.
     */
    @Query("""
            select j.id as id, j.workerId as workerId
            from Job j
            where j.status = RUNNING and j.startedAt < :seenBefore
              and not exists (select 1 from Worker w where w.id = j.workerId and w.lastSeenAt >= :seenBefore)
            """)
    List<LostJob> findLostRunning(Instant seenBefore);

    /**
     * Takes a QUEUED job for running, in the name of one worker.
     *
     * @return 1 if this call took the job, 0 if it was not QUEUED any more
     */
    @Modifying
    @Transactional
    @Query("""
            update Job j
            set j.status = RUNNING, j.workerId = :workerId, j.attempt = j.attempt + 1, j.startedAt = :now
            where j.id = :id and j.status = QUEUED
            """)
    int claim(UUID id, String workerId, Instant now);

    /**
     * Writes the final status and result of a job the given worker is running.
     *
     * @return 1 if the result was written, 0 if the job was not RUNNING for that worker any more
     */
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

    /**
     * Cancels a job that has not finished. A QUEUED job then never runs. A RUNNING job is stopped
     * separately; its result is dropped, because {@link #finish} only writes to a RUNNING job.
     *
     * @return 1 if the job was cancelled, 0 if it had already finished
     */
    @Modifying
    @Transactional
    @Query("""
            update Job j
            set j.status = CANCELLED, j.finishedAt = :now
            where j.id = :id and j.status in (QUEUED, RUNNING)
            """)
    int cancel(UUID id, Instant now);

    /**
     * Fails a job whose worker stopped while running it. Called by that worker when it starts
     * again, and by the API when the worker has sent no heartbeat for a while.
     *
     * @return 1 if the job was failed, 0 if it was not RUNNING for that worker any more
     */
    @Modifying
    @Transactional
    @Query("""
            update Job j
            set j.status = FAILED, j.failureReason = WORKER_LOST, j.finishedAt = :now
            where j.id = :id and j.status = RUNNING and j.workerId = :workerId
            """)
    int failAsLost(UUID id, String workerId, Instant now);
}
