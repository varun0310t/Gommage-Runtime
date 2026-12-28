package io.gommage.api.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.gommage.api.auth.Caller;
import io.gommage.api.messaging.JobPublisher;
import io.gommage.api.messaging.QueueUnavailableException;
import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.Job;
import io.gommage.jobstore.JobRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What the service does when Kafka cannot be reached. Uses stand-ins, so it needs no Docker. */
class JobServiceTests {

    private static final UUID ID = UUID.randomUUID();
    private static final Caller CALLER = new Caller(UUID.randomUUID(), "claude-code");

    private final JobRepository jobs = mock(JobRepository.class);
    private final JobPublisher publisher = mock(JobPublisher.class);
    private final JobService service = new JobService(
            jobs,
            publisher,
            new JobProperties(
                    Set.of("python"), 65536, new JobProperties.Limits(500, 256, 10), new JobProperties.Limits(2000, 1024, 60)));

    @Test
    void aJobThatCannotBeQueuedIsRemovedAgainAndTheCallerIsTold() {
        Job saved = jobWith(JobStatus.QUEUED);
        when(jobs.save(any(Job.class))).thenReturn(saved);
        doThrow(new QueueUnavailableException("broker down", null)).when(publisher).publishJob(ID);

        assertThatThrownBy(() -> service.submit(CALLER, new SubmitJobRequest("python", "print(1)", null, null)))
                .isInstanceOf(QueueUnavailableException.class);

        // Otherwise the job would stay QUEUED for ever, with no message to bring a worker to it.
        verify(jobs).deleteById(ID);
    }

    @Test
    void aJobIsStillCancelledWhenTheWorkersCannotBeTold() {
        Job cancelled = jobWith(JobStatus.CANCELLED);
        when(jobs.findByIdAndAccountId(ID, CALLER.accountId())).thenReturn(Optional.of(cancelled));
        when(jobs.cancel(any(UUID.class), any(Instant.class))).thenReturn(1);
        doThrow(new QueueUnavailableException("broker down", null)).when(publisher).publishCancel(ID);

        assertThat(service.cancel(CALLER, ID).getStatus()).isEqualTo(JobStatus.CANCELLED);
    }

    @Test
    void theWorkersAreNotToldAboutACancelThatDidNotHappen() {
        Job finished = jobWith(JobStatus.SUCCEEDED);
        when(jobs.findByIdAndAccountId(ID, CALLER.accountId())).thenReturn(Optional.of(finished));
        when(jobs.cancel(any(UUID.class), any(Instant.class))).thenReturn(0);

        assertThatThrownBy(() -> service.cancel(CALLER, ID)).isInstanceOf(JobAlreadyFinishedException.class);

        verify(publisher, never()).publishCancel(any());
        verify(publisher, never()).publishEnd(any());
    }

    private static Job jobWith(JobStatus status) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn(ID);
        when(job.getStatus()).thenReturn(status);
        return job;
    }
}
