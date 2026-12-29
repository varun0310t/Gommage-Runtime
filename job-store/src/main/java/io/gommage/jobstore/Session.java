package io.gommage.jobstore;

import io.gommage.common.session.NetworkLevel;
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
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** No setters: after STARTING, every change is an update query in {@link SessionRepository}. */
@Entity
@Table(name = "sessions")
public class Session {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false)
    private UUID accountId;

    /** The name of the key that started it. Null for sessions from before there were keys. */
    private String createdBy;

    /** Opens this session's files and nothing else. */
    @Column(nullable = false)
    private String filesKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private SessionStatus status;

    /** Null until ENDED. */
    @Enumerated(EnumType.STRING)
    private SessionEndReason endReason;

    /** Such as "python": an image and the languages it runs. */
    @Column(nullable = false)
    private String environment;

    /** Copied from its environment when it started. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private NetworkLevel network;

    /** Only for an ALLOWLIST network. */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, columnDefinition = "text[]")
    private List<String> allowedHosts;

    /** Such as "small". The numbers it stood for are kept below. Null for sessions from before sizes. */
    private String size;

    @Column(nullable = false)
    private int cpuMillicores;

    /** For its programs. /workspace is held in memory too, on top. */
    @Column(nullable = false)
    private int memoryMb;

    @Column(nullable = false)
    private int workspaceMb;

    @Column(nullable = false)
    private int processes;

    @Column(nullable = false)
    private int idleTimeoutSec;

    @Column(nullable = false)
    private int maxLifetimeSec;

    /** Set from the start, so the session reserves room on its worker before its container exists. */
    @Column(nullable = false)
    private String workerId;

    /** Null while STARTING. */
    private String containerId;

    @Column(nullable = false)
    private Instant createdAt;

    /** The last exec or file request, or when it became ACTIVE. */
    private Instant lastUsedAt;

    private Instant endedAt;

    protected Session() {
        // for JPA
    }

    public Session(
            UUID accountId,
            String createdBy,
            String filesKey,
            String environment,
            NetworkLevel network,
            List<String> allowedHosts,
            String size,
            int cpuMillicores,
            int memoryMb,
            int workspaceMb,
            int processes,
            int idleTimeoutSec,
            int maxLifetimeSec,
            String workerId) {
        this.accountId = accountId;
        this.createdBy = createdBy;
        this.filesKey = filesKey;
        this.status = SessionStatus.STARTING;
        this.environment = environment;
        this.network = network;
        this.allowedHosts = List.copyOf(allowedHosts);
        this.size = size;
        this.cpuMillicores = cpuMillicores;
        this.memoryMb = memoryMb;
        this.workspaceMb = workspaceMb;
        this.processes = processes;
        this.idleTimeoutSec = idleTimeoutSec;
        this.maxLifetimeSec = maxLifetimeSec;
        this.workerId = workerId;
        this.createdAt = Instant.now();
    }

    public Instant expiresAt() {
        return createdAt.plusSeconds(maxLifetimeSec);
    }

    public UUID getId() {
        return id;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public String getFilesKey() {
        return filesKey;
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

    public NetworkLevel getNetwork() {
        return network;
    }

    public List<String> getAllowedHosts() {
        return allowedHosts;
    }

    public String getSize() {
        return size;
    }

    public int getCpuMillicores() {
        return cpuMillicores;
    }

    public int getMemoryMb() {
        return memoryMb;
    }

    public int getWorkspaceMb() {
        return workspaceMb;
    }

    public int getProcesses() {
        return processes;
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
