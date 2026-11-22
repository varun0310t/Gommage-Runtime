package io.gommage.jobstore;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * One row of the workers table: a worker process that can hold sessions, and how to reach it.
 * Rows are written by {@link WorkerRepository#register} and {@link WorkerRepository#heartbeat}
 * only, so this class has no constructor for new rows and no setters.
 */
@Entity
@Table(name = "workers")
public class Worker {

    /** The worker's id, the same one it puts on the jobs it claims. */
    @Id
    private String id;

    /** Where the worker's internal HTTP port is, such as http://localhost:8081. */
    @Column(nullable = false)
    private String baseUrl;

    /** How many sessions the worker may hold at the same time. */
    @Column(nullable = false)
    private int maxSessions;

    /** When the worker process last started. */
    @Column(nullable = false)
    private Instant startedAt;

    /** The worker's last heartbeat. */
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

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getLastSeenAt() {
        return lastSeenAt;
    }
}
