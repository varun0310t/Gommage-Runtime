package io.gommage.jobstore;

import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.SessionStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * One row of the sessions table. A session is created as STARTING on the worker chosen for it;
 * every change after that is made by an update query in {@link SessionRepository} that checks the
 * current status, so this class has no setters.
 */
@Entity
@Table(name = "sessions")
public class Session {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private SessionStatus status;

    /** Why the session ended. Null until it has. */
    @Enumerated(EnumType.STRING)
    private SessionEndReason endReason;

    /** What the session was started as, such as "python": an image and the exec kinds it runs. */
    @Column(nullable = false)
    private String environment;

    @Column(nullable = false)
    private int cpuMillicores;

    @Column(nullable = false)
    private int memoryMb;

    @Column(nullable = false)
    private int idleTimeoutSec;

    @Column(nullable = false)
    private int maxLifetimeSec;

    /** The worker that holds the session. Set from the start, so it reserves room there. */
    @Column(nullable = false)
    private String workerId;

    /** The Docker container. Null while the session is STARTING. */
    private String containerId;

    @Column(nullable = false)
    private Instant createdAt;

    /** When the last exec finished, or when the session became ACTIVE if it has had none. */
    private Instant lastUsedAt;

    private Instant endedAt;

    protected Session() {
        // for JPA
    }

    /** A new session, about to be started on the given worker. */
    public Session(
            String environment, int cpuMillicores, int memoryMb, int idleTimeoutSec, int maxLifetimeSec, String workerId) {
        this.status = SessionStatus.STARTING;
        this.environment = environment;
        this.cpuMillicores = cpuMillicores;
        this.memoryMb = memoryMb;
        this.idleTimeoutSec = idleTimeoutSec;
        this.maxLifetimeSec = maxLifetimeSec;
        this.workerId = workerId;
        this.createdAt = Instant.now();
    }

    /** When the session reaches its maximum lifetime and is ended, unless it ends sooner. */
    public Instant expiresAt() {
        return createdAt.plusSeconds(maxLifetimeSec);
    }

    public UUID getId() {
        return id;
    }

    public SessionStatus getStatus() {
        return status;
    }

    public SessionEndReason getEndReason() {
        return endReason;
    }

    public String getEnvironment() {
        return environment;
    }

    public int getCpuMillicores() {
        return cpuMillicores;
    }

    public int getMemoryMb() {
        return memoryMb;
    }

    public int getIdleTimeoutSec() {
        return idleTimeoutSec;
    }

    public int getMaxLifetimeSec() {
        return maxLifetimeSec;
    }

    public String getWorkerId() {
        return workerId;
    }

    public String getContainerId() {
        return containerId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getLastUsedAt() {
        return lastUsedAt;
    }

    public Instant getEndedAt() {
        return endedAt;
    }
}
