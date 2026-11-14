package io.gommage.api.job;

import io.gommage.common.job.JobStatus;
import io.gommage.sandbox.SandboxProperties;
import io.gommage.sandbox.SandboxRunner;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class JobService {

    private final JobRepository jobs;
    private final JobDispatcher dispatcher;
    private final SandboxRunner sandbox;
    private final JobProperties properties;
    private final Set<String> languages;

    public JobService(
            JobRepository jobs,
            JobDispatcher dispatcher,
            SandboxRunner sandbox,
            JobProperties properties,
            SandboxProperties sandboxProperties) {
        this.jobs = jobs;
        this.dispatcher = dispatcher;
        this.sandbox = sandbox;
        this.properties = properties;
        this.languages = new TreeSet<>(sandboxProperties.languages().keySet());
    }

    /**
     * Stores the job as QUEUED and hands it over to run in the background. Not one transaction
     * around both steps on purpose: the row must be committed before a background thread looks
     * for it.
     */
    public Job submit(SubmitJobRequest request) {
        if (!languages.contains(request.language())) {
            throw new InvalidJobException(
                    "Unsupported language '" + request.language() + "'. Supported: " + languages);
        }
        if (request.code().getBytes(StandardCharsets.UTF_8).length > properties.maxCodeBytes()) {
            throw new InvalidJobException("code is larger than " + properties.maxCodeBytes() + " bytes");
        }
        // PostgreSQL cannot store this character in a text column.
        if (request.code().indexOf('\0') >= 0 || (request.stdin() != null && request.stdin().indexOf('\0') >= 0)) {
            throw new InvalidJobException("code and stdin must not contain the NUL character");
        }

        SubmitJobRequest.Limits asked = request.limits() == null
                ? new SubmitJobRequest.Limits(null, null, null)
                : request.limits();
        JobProperties.Limits defaults = properties.defaultLimits();
        JobProperties.Limits max = properties.maxLimits();
        Job job = jobs.save(new Job(
                request.language(),
                request.code(),
                request.stdin(),
                limit("cpuMillicores", asked.cpuMillicores(), defaults.cpuMillicores(), max.cpuMillicores()),
                limit("memoryMb", asked.memoryMb(), defaults.memoryMb(), max.memoryMb()),
                limit("timeoutSec", asked.timeoutSec(), defaults.timeoutSec(), max.timeoutSec())));

        dispatcher.dispatch(job.getId());
        return job;
    }

    /**
     * Cancels a job that is QUEUED or RUNNING. The status changes at once; if the job is running,
     * its container is stopped right after.
     *
     * @throws JobNotFoundException if there is no such job
     * @throws JobAlreadyFinishedException if the job already has a final status
     */
    public Job cancel(UUID id) {
        get(id);
        if (jobs.cancel(id, Instant.now()) == 0) {
            throw new JobAlreadyFinishedException(id);
        }
        sandbox.kill(id);
        return get(id);
    }

    @Transactional(readOnly = true)
    public Job get(UUID id) {
        return jobs.findById(id).orElseThrow(() -> new JobNotFoundException(id));
    }

    /** One page of jobs, newest first. A null status means every status. */
    @Transactional(readOnly = true)
    public Page<Job> list(JobStatus status, int page, int size) {
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));
        return status == null ? jobs.findAll(pageable) : jobs.findByStatus(status, pageable);
    }

    private static int limit(String name, Integer asked, int defaultValue, int max) {
        if (asked == null) {
            return defaultValue;
        }
        if (asked > max) {
            throw new InvalidJobException("limits." + name + " must be at most " + max);
        }
        return asked;
    }
}
