package io.gommage.jobstore;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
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
 * No setters: after QUEUED, every change is an update query in {@link JobRepository} that checks
 * the current status. The table's container_id column is left unmapped until something uses it.
 */
@Entity
@Table(name = "jobs")
public class Job {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false)
    private UUID accountId;

    /** The name of the key that started it. Null for jobs from before there were keys. */
    private String createdBy;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private JobStatus status;

    @Enumerated(EnumType.STRING)
    private FailureReason failureReason;

    @Column(nullable = false)
    private String language;

    @Column(nullable = false)
    private String code;

    private String stdin;

    @Column(nullable = false)
    private int cpuMillicores;

    @Column(nullable = false)
    private int memoryMb;

    @Column(nullable = false)
    private int timeoutSec;

    private Integer exitCode;

    private String stdout;

    private String stderr;

    @Column(nullable = false)
    private boolean outputTruncated;

    private Long durationMs;

    private Long peakMemoryBytes;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant startedAt;

    private Instant finishedAt;

    /** Null while QUEUED. */
    private String workerId;

    @Column(nullable = false)
    private int attempt;

    protected Job() {
        // for JPA
    }

    public Job(
            UUID accountId,
            String createdBy,
            String language,
            String code,
            String stdin,
            int cpuMillicores,
            int memoryMb,
            int timeoutSec) {
        this.accountId = accountId;
        this.createdBy = createdBy;
        this.status = JobStatus.QUEUED;
        this.language = language;
        this.code = code;
        this.stdin = stdin;
        this.cpuMillicores = cpuMillicores;
        this.memoryMb = memoryMb;
        this.timeoutSec = timeoutSec;
        this.createdAt = Instant.now();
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

    public JobStatus getStatus() {
        return status;
    }

    public FailureReason getFailureReason() {
        return failureReason;
    }

    public String getLanguage() {
        return language;
    }

    public String getCode() {
        return code;
    }

    public String getStdin() {
        return stdin;
    }

    public int getCpuMillicores() {
        return cpuMillicores;
    }

    public int getMemoryMb() {
        return memoryMb;
    }

    public int getTimeoutSec() {
        return timeoutSec;
    }

    public Integer getExitCode() {
        return exitCode;
    }

    public String getStdout() {
        return stdout;
    }

    public String getStderr() {
        return stderr;
    }

    public boolean isOutputTruncated() {
        return outputTruncated;
    }

    public Long getDurationMs() {
        return durationMs;
    }

    public Long getPeakMemoryBytes() {
        return peakMemoryBytes;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }

    public String getWorkerId() {
        return workerId;
    }

    public int getAttempt() {
        return attempt;
    }
}
