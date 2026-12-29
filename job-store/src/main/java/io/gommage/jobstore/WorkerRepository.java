package io.gommage.jobstore;

import io.gommage.common.session.NetworkLevel;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/** Each worker writes its own row and keeps it fresh. The API reads them to place sessions. */
public interface WorkerRepository extends JpaRepository<Worker, String> {

    default void register(
            String id,
            String baseUrl,
            String accessKey,
            int maxSessions,
            int sessionMemoryMb,
            NetworkLevel maxNetwork,
            Instant now) {
        register(id, baseUrl, accessKey, maxSessions, sessionMemoryMb, maxNetwork.name(), now);
    }

    /** @param maxNetwork a {@link NetworkLevel}'s name. A native query would bind the enum as a number. */
    @Modifying
    @Transactional
    @Query(nativeQuery = true, value = """
            insert into workers (id, base_url, access_key, max_sessions, session_memory_mb, max_network,
                                 started_at, last_seen_at)
            values (:id, :baseUrl, :accessKey, :maxSessions, :sessionMemoryMb, :maxNetwork, :now, :now)
            on conflict (id) do update
            set base_url = excluded.base_url, access_key = excluded.access_key,
                max_sessions = excluded.max_sessions, session_memory_mb = excluded.session_memory_mb,
                max_network = excluded.max_network, started_at = excluded.started_at,
                last_seen_at = excluded.last_seen_at
            """)
    void register(
            String id,
            String baseUrl,
            String accessKey,
            int maxSessions,
            int sessionMemoryMb,
            String maxNetwork,
            Instant now);

    /** @return 0 if the row was deleted, and the worker must register again */
    @Modifying
    @Transactional
    @Query("update Worker w set w.lastSeenAt = :now where w.id = :id")
    int heartbeat(String id, Instant now);

    /**
     * Those that give one of the network levels, with a place and neededMemoryMb left, the one with
     * the most memory left first. A STARTING session counts, so its room is taken before its
     * container exists.
     *
     * @param levels such as {@link NetworkLevel#orWider()} of the session's level
     */
    @Query("""
            select w.id as id, w.baseUrl as baseUrl, w.accessKey as accessKey, count(s.id) as liveSessions,
                   coalesce(sum(s.memoryMb + s.workspaceMb), 0) as usedMemoryMb
            from Worker w
            left join Session s on s.workerId = w.id and s.status in (STARTING, ACTIVE)
            where w.lastSeenAt > :seenSince and w.maxNetwork in :levels
            group by w.id, w.baseUrl, w.accessKey, w.maxSessions, w.sessionMemoryMb
            having count(s.id) < w.maxSessions
               and coalesce(sum(s.memoryMb + s.workspaceMb), 0) + :neededMemoryMb <= w.sessionMemoryMb
            order by w.sessionMemoryMb - coalesce(sum(s.memoryMb + s.workspaceMb), 0) desc, count(s.id), w.id
            """)
    List<WorkerLoad> findWithRoom(Instant seenSince, int neededMemoryMb, Collection<NetworkLevel> levels);

    /** Whether any live worker gives one of the levels, full or not. */
    boolean existsByLastSeenAtAfterAndMaxNetworkIn(Instant seenSince, Collection<NetworkLevel> levels);
}
