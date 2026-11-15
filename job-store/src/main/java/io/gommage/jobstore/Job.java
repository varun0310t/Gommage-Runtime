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
 * One row of the jobs table. A job is created as QUEUED; every change after that is made by an
 * update query in {@link JobRepository} that checks the current status, so this class has no
 * setters. The table also has container_id and heartbeat_at columns, which are mapped when the
 * code that uses them exists.
 */
@Entity
@Table(name = "jobs")
public class Job {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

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

    /** The worker that claimed the job. Null while the job is QUEUED. */
    private String workerId;

    /** How many times a worker has claimed the job. */
    @Column(nullable = false)
    private int attempt;

    protected Job() {
        // for JPA
    }

    /** A new job, waiting to run. */
    public Job(String language, String code, String stdin, int cpuMillicores, int memoryMb, int timeoutSec) {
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
