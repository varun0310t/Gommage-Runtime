package io.gommage.api.job;

import io.gommage.api.auth.Caller;
import io.gommage.api.messaging.JobPublisher;
import io.gommage.api.messaging.QueueUnavailableException;
import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.Job;
import io.gommage.jobstore.JobRepository;
import io.gommage.jobstore.ListedJob;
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
     * PostgreSQL and Kafka cannot share a transaction. The row is committed first, so a worker that
     * gets the message always finds the job. If the message cannot be sent, the row is removed
     * again, so no job is left QUEUED with nobody coming for it.
     */
    public Job submit(Caller caller, SubmitJobRequest request) {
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
                caller.accountId(),
                caller.keyName(),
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

    /** The status changes at once. The worker running the job is told afterwards, to stop its container. */
    public Job cancel(Caller caller, UUID id) {
        get(caller, id);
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
        return get(caller, id);
    }

    /** @throws JobNotFoundException also for another account's job, which nobody else may know about */
    @Transactional(readOnly = true)
    public Job get(Caller caller, UUID id) {
        return jobs.findByIdAndAccountId(id, caller.accountId()).orElseThrow(() -> new JobNotFoundException(id));
    }

    /** The account's, newest first. A null status means every status. */
    @Transactional(readOnly = true)
    public Page<ListedJob> list(Caller caller, JobStatus status, int page, int size) {
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));
        return status == null
                ? jobs.findByAccountId(caller.accountId(), pageable)
                : jobs.findByAccountIdAndStatus(caller.accountId(), status, pageable);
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
