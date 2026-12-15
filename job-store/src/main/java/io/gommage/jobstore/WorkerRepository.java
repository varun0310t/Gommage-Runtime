package io.gommage.jobstore;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/** Each worker writes its own row and keeps it fresh. The API reads them to place sessions. */
public interface WorkerRepository extends JpaRepository<Worker, String> {

    @Modifying
    @Transactional
    @Query(nativeQuery = true, value = """
            insert into workers (id, base_url, max_sessions, session_memory_mb, started_at, last_seen_at)
            values (:id, :baseUrl, :maxSessions, :sessionMemoryMb, :now, :now)
            on conflict (id) do update
            set base_url = excluded.base_url, max_sessions = excluded.max_sessions,
                session_memory_mb = excluded.session_memory_mb,
                started_at = excluded.started_at, last_seen_at = excluded.last_seen_at
            """)
    void register(String id, String baseUrl, int maxSessions, int sessionMemoryMb, Instant now);

    /** @return 0 if the row was deleted, and the worker must register again */
    @Modifying
    @Transactional
    @Query("update Worker w set w.lastSeenAt = :now where w.id = :id")
    int heartbeat(String id, Instant now);

    /**
     * Those with a place and neededMemoryMb left, the one with the most memory left first. A
     * STARTING session counts, so its room is taken before its container exists.
     */
    @Query("""
            select w.id as id, w.baseUrl as baseUrl, count(s.id) as liveSessions,
                   coalesce(sum(s.memoryMb + s.workspaceMb), 0) as usedMemoryMb
            from Worker w
            left join Session s on s.workerId = w.id and s.status in (STARTING, ACTIVE)
            where w.lastSeenAt > :seenSince
            group by w.id, w.baseUrl, w.maxSessions, w.sessionMemoryMb
            having count(s.id) < w.maxSessions
               and coalesce(sum(s.memoryMb + s.workspaceMb), 0) + :neededMemoryMb <= w.sessionMemoryMb
            order by w.sessionMemoryMb - coalesce(sum(s.memoryMb + s.workspaceMb), 0) desc, count(s.id), w.id
            """)
    List<WorkerLoad> findWithRoom(Instant seenSince, int neededMemoryMb);
}
