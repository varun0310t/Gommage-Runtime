package io.gommage.jobstore;

import io.gommage.common.session.SessionEndReason;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/**
 * The sessions table. As in {@link JobRepository}, every status change is one UPDATE that names
 * the status it expects to find and returns how many rows it changed. The API and the worker can
 * both end a session, and an end that comes second changes nothing, so the first reason stays.
 */
public interface SessionRepository extends JpaRepository<Session, UUID> {

    /** The ids of the sessions the given worker holds or is starting. */
    @Query("select s.id from Session s where s.workerId = :workerId and s.status in (STARTING, ACTIVE)")
    List<UUID> findLiveIdsOfWorker(String workerId);

    /**
     * Marks a session as running once its worker has started the container.
     *
     * @return 1 if the session became ACTIVE, 0 if it was not STARTING any more (it was ended
     *     while the container was being started)
     */
    @Modifying
    @Transactional
    @Query("""
            update Session s
            set s.status = ACTIVE, s.containerId = :containerId, s.lastUsedAt = :now
            where s.id = :id and s.status = STARTING
            """)
    int activate(UUID id, String containerId, Instant now);

    /**
     * Records that an exec has just finished in the session.
     *
     * @return 1 if it was recorded, 0 if the session is not ACTIVE
     */
    @Modifying
    @Transactional
    @Query("update Session s set s.lastUsedAt = :now where s.id = :id and s.status = ACTIVE")
    int touch(UUID id, Instant now);

    /**
     * Ends a session that has not ended yet.
     *
     * @return 1 if the session was ended, 0 if it had already ended
     */
    @Modifying
    @Transactional
    @Query("""
            update Session s
            set s.status = ENDED, s.endReason = :reason, s.endedAt = :now
            where s.id = :id and s.status in (STARTING, ACTIVE)
            """)
    int end(UUID id, SessionEndReason reason, Instant now);

    /**
     * Ends every session of one worker that has not ended yet, such as when the worker starts again
     * after a crash and its containers are gone.
     *
     * @return how many sessions were ended
     */
    @Modifying
    @Transactional
    @Query("""
            update Session s
            set s.status = ENDED, s.endReason = :reason, s.endedAt = :now
            where s.workerId = :workerId and s.status in (STARTING, ACTIVE)
            """)
    int endAllOfWorker(String workerId, SessionEndReason reason, Instant now);

    /**
     * Ends, as WORKER_LOST, every session that has not ended and whose worker has sent no
     * heartbeat since the given moment, or has no row at all.
     *
     * @return how many sessions were ended
     */
    @Modifying
    @Transactional
    @Query("""
            update Session s
            set s.status = ENDED, s.endReason = WORKER_LOST, s.endedAt = :now
            where s.status in (STARTING, ACTIVE)
              and not exists (select 1 from Worker w where w.id = s.workerId and w.lastSeenAt >= :seenBefore)
            """)
    int endOnLostWorkers(Instant seenBefore, Instant now);
}
