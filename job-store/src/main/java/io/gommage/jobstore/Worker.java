package io.gommage.jobstore;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * Written only by {@link WorkerRepository#register} and {@link WorkerRepository#heartbeat}, so it
 * has no constructor for new rows and no setters.
 */
@Entity
@Table(name = "workers")
public class Worker {

    /** The same id it puts on the jobs it claims. */
    @Id
    private String id;

    /** Its internal port, such as http://127.0.0.1:8081. */
    @Column(nullable = false)
    private String baseUrl;

    @Column(nullable = false)
    private int maxSessions;

    /** The memory and /workspace of its live sessions add up to at most this. */
    @Column(nullable = false)
    private int sessionMemoryMb;

    @Column(nullable = false)
    private Instant startedAt;

    @Column(nullable = false)
    private Instant lastSeenAt;

    protected Worker() {
        // for JPA
    }

    public String getId() {
        return id;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public int getMaxSessions() {
        return maxSessions;
    }

    public int getSessionMemoryMb() {
        return sessionMemoryMb;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getLastSeenAt() {
        return lastSeenAt;
    }
}
