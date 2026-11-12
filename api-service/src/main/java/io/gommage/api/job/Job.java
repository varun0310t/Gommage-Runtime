package io.gommage.api.job;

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
 * One row of the jobs table. The table also has columns the worker will use (worker_id,
 * container_id, attempt, heartbeat_at, failure_reason); they are mapped when that code exists.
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

    @Column(nullable = false)
    private String language;

    @Column(nullable = false)
    private String code;

    private String stdin;

    @Column(nullable = false)
    private int cpuMillis;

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

    protected Job() {
        // for JPA
    }

    /** A new job, waiting to run. */
    public Job(String language, String code, String stdin, int cpuMillis, int memoryMb, int timeoutSec) {
        this.status = JobStatus.QUEUED;
        this.language = language;
        this.code = code;
        this.stdin = stdin;
        this.cpuMillis = cpuMillis;
        this.memoryMb = memoryMb;
        this.timeoutSec = timeoutSec;
        this.createdAt = Instant.now();
    }

    public void start(Instant at) {
        this.status = JobStatus.RUNNING;
        this.startedAt = at;
    }

    public void succeed(String stdout, String stderr, long durationMs, Instant at) {
        this.status = JobStatus.SUCCEEDED;
        this.exitCode = 0;
        this.stdout = stdout;
        this.stderr = stderr;
        this.durationMs = durationMs;
        this.finishedAt = at;
    }

    public UUID getId() {
        return id;
    }

    public JobStatus getStatus() {
        return status;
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

    public int getCpuMillis() {
        return cpuMillis;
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
}
