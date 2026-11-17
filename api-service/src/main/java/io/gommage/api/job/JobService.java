package io.gommage.api.job;

import io.gommage.api.messaging.JobPublisher;
import io.gommage.api.messaging.QueueUnavailableException;
import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.Job;
import io.gommage.jobstore.JobRepository;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class JobService {

    private static final Logger log = LoggerFactory.getLogger(JobService.class);

    private final JobRepository jobs;
    private final JobPublisher publisher;
    private final JobProperties properties;
    private final Set<String> languages;

    public JobService(JobRepository jobs, JobPublisher publisher, JobProperties properties) {
        this.jobs = jobs;
        this.publisher = publisher;
        this.properties = properties;
        this.languages = new TreeSet<>(properties.languages());
    }

    /**
     * Stores the job as QUEUED, then hands its id to the workers through Kafka.
     *
     * <p>The two steps cannot be one transaction, because PostgreSQL and Kafka are separate
     * systems. The row is committed first, so a worker that gets the message always finds the
     * job. If the message cannot be sent, the row is removed again and the caller gets an error,
     * so no job is left QUEUED with nobody coming for it.
     *
     * @throws QueueUnavailableException if the job could not be handed to the workers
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

        try {
            publisher.publishJob(job.getId());
        } catch (QueueUnavailableException e) {
            jobs.deleteById(job.getId());
            throw e;
        }
        return job;
    }

    /**
     * Cancels a job that is QUEUED or RUNNING. The status changes at once. The workers are then
     * told, so the one running the job stops its container.
     *
     * @throws JobNotFoundException if there is no such job
     * @throws JobAlreadyFinishedException if the job already has a final status
     */
    public Job cancel(UUID id) {
        get(id);
        if (jobs.cancel(id, Instant.now()) == 0) {
            throw new JobAlreadyFinishedException(id);
        }
        try {
            publisher.publishCancel(id);
            // For clients watching the job. No worker announces this end: a queued job never
            // reaches one, and a worker whose job was cancelled under it stays silent.
            publisher.publishEnd(id);
        } catch (QueueUnavailableException e) {
            // The job is cancelled either way. Without the signal a running container is not
            // stopped early: it runs to its time limit and its result is dropped. Clients
            // watching the job are told a few seconds late, by the check in JobStreams.
            log.warn("Job {} is cancelled, but the workers could not be told", id, e);
        }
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
