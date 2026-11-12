package io.gommage.api.job;

import io.gommage.common.job.JobStatus;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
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
    private final JobProperties properties;

    public JobService(JobRepository jobs, JobProperties properties) {
        this.jobs = jobs;
        this.properties = properties;
    }

    @Transactional
    public Job submit(SubmitJobRequest request) {
        if (!properties.languages().contains(request.language())) {
            throw new InvalidJobException(
                    "Unsupported language '" + request.language() + "'. Supported: " + properties.languages());
        }
        if (request.code().getBytes(StandardCharsets.UTF_8).length > properties.maxCodeBytes()) {
            throw new InvalidJobException("code is larger than " + properties.maxCodeBytes() + " bytes");
        }

        SubmitJobRequest.Limits asked = request.limits();
        JobProperties.Limits defaults = properties.defaultLimits();
        JobProperties.Limits max = properties.maxLimits();
        Job job = new Job(
                request.language(),
                request.code(),
                request.stdin(),
                limit("cpuMillis", asked == null ? null : asked.cpuMillis(), defaults.cpuMillis(), max.cpuMillis()),
                limit("memoryMb", asked == null ? null : asked.memoryMb(), defaults.memoryMb(), max.memoryMb()),
                limit("timeoutSec", asked == null ? null : asked.timeoutSec(), defaults.timeoutSec(), max.timeoutSec()));

        // Placeholder until the sandbox runner exists: no code runs, and every job succeeds at once
        // with empty output.
        Instant now = Instant.now();
        job.start(now);
        job.succeed("", "", 0, now);

        return jobs.save(job);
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
