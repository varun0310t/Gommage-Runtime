package io.gommage.jobstore;

import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.SessionStatus;
import java.time.Instant;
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
 * As in {@link JobRepository}, every status change names the status it expects. The API and the
 * worker can both end a session: the second end changes nothing, so the first reason stays.
 */
public interface SessionRepository extends JpaRepository<Session, UUID> {

    /** Empty for another account's session, as for one that does not exist. */
    Optional<Session> findByIdAndAccountId(UUID id, UUID accountId);

    Optional<Session> findByFilesKey(String filesKey);

    Page<Session> findByAccountId(UUID accountId, Pageable pageable);

    Page<Session> findByAccountIdAndStatus(UUID accountId, SessionStatus status, Pageable pageable);

    @Query("select s.id from Session s where s.workerId = :workerId and s.status in (STARTING, ACTIVE)")
    List<UUID> findLiveIdsOfWorker(String workerId);

    /** @return 0 if the session was ended while its container was being started */
    @Modifying
    @Transactional
    @Query("""
            update Session s
            set s.status = ACTIVE, s.containerId = :containerId, s.lastUsedAt = :now
            where s.id = :id and s.status = STARTING
            """)
    int activate(UUID id, String containerId, Instant now);

    @Modifying
    @Transactional
    @Query("update Session s set s.lastUsedAt = :now where s.id = :id and s.status = ACTIVE")
    int touch(UUID id, Instant now);

    @Modifying
    @Transactional
    @Query("""
            update Session s
            set s.status = ENDED, s.endReason = :reason, s.endedAt = :now
            where s.id = :id and s.status in (STARTING, ACTIVE)
            """)
    int end(UUID id, SessionEndReason reason, Instant now);

    /** Such as when the worker starts again after a crash, and its containers are gone. */
    @Modifying
    @Transactional
    @Query("""
            update Session s
            set s.status = ENDED, s.endReason = :reason, s.endedAt = :now
            where s.workerId = :workerId and s.status in (STARTING, ACTIVE)
            """)
    int endAllOfWorker(String workerId, SessionEndReason reason, Instant now);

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
