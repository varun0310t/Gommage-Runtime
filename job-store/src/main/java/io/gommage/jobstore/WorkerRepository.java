package io.gommage.jobstore;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/**
 * The workers table. Each worker writes its own row when it starts and keeps it fresh with a
 * heartbeat; the API reads the rows to find a live worker for a new session.
 */
public interface WorkerRepository extends JpaRepository<Worker, String> {

    /**
     * Writes this worker's row, or replaces it when the worker has run before. Called once when
     * the worker starts.
     */
    @Modifying
    @Transactional
    @Query(nativeQuery = true, value = """
            insert into workers (id, base_url, max_sessions, started_at, last_seen_at)
            values (:id, :baseUrl, :maxSessions, :now, :now)
            on conflict (id) do update
            set base_url = excluded.base_url, max_sessions = excluded.max_sessions,
                started_at = excluded.started_at, last_seen_at = excluded.last_seen_at
            """)
    void register(String id, String baseUrl, int maxSessions, Instant now);

    /**
     * Records that the worker is still alive.
     *
     * @return 1 if the row was updated, 0 if the worker has no row (it was deleted) and must
     *     register again
     */
    @Modifying
    @Transactional
    @Query("update Worker w set w.lastSeenAt = :now where w.id = :id")
    int heartbeat(String id, Instant now);

    /**
     * The workers that sent a heartbeat after the given moment and hold fewer sessions than they
     * may, least busy first. A session counts from the moment its row is inserted as STARTING, so
     * the room it takes is reserved before its container exists.
     */
    @Query("""
            select w.id as id, w.baseUrl as baseUrl, count(s.id) as liveSessions
            from Worker w
            left join Session s on s.workerId = w.id and s.status in (STARTING, ACTIVE)
            where w.lastSeenAt > :seenSince
            group by w.id, w.baseUrl, w.maxSessions
            having count(s.id) < w.maxSessions
            order by count(s.id), w.id
            """)
    List<WorkerLoad> findWithRoom(Instant seenSince);
}
