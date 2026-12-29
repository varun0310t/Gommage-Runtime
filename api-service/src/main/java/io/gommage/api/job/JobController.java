package io.gommage.api.job;

import io.gommage.api.auth.Caller;
import io.gommage.api.stream.JobStreams;
import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.Job;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1/jobs")
public class JobController {

    private final JobService jobService;
    private final JobStreams streams;

    public JobController(JobService jobService, JobStreams streams) {
        this.jobService = jobService;
        this.streams = streams;
    }

    @PostMapping
    public ResponseEntity<JobAcceptedResponse> submit(@Valid @RequestBody SubmitJobRequest request) {
        Job job = jobService.submit(Caller.current(), request);
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/jobs/" + job.getId()))
                .body(JobAcceptedResponse.from(job));
    }

    @GetMapping("/{id}")
    public JobResponse get(@PathVariable UUID id) {
        return JobResponse.from(jobService.get(Caller.current(), id));
    }

    /**
     * Stdout and stderr events while the job runs, then one done event. A job that has already
     * ended answers with its whole output and done at once.
     *
     * @param lastEventId sent by a client that connects again: the stream goes on after that event
     */
    @GetMapping("/{id}/stream")
    public SseEmitter stream(
            @PathVariable UUID id, @RequestHeader(name = "Last-Event-ID", required = false) String lastEventId) {
        return streams.open(jobService.get(Caller.current(), id), pieceNumber(lastEventId));
    }

    @PostMapping("/{id}/cancel")
    public ResponseEntity<JobAcceptedResponse> cancel(@PathVariable UUID id) {
        return ResponseEntity.accepted().body(JobAcceptedResponse.from(jobService.cancel(Caller.current(), id)));
    }

    @GetMapping
    public JobListResponse list(
            @RequestParam(required = false) JobStatus status,
            // No list is that long. The rows to skip are counted in an int, which a higher page could overflow.
            @RequestParam(defaultValue = "0") @Min(0) @Max(1_000_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return JobListResponse.from(jobService.list(Caller.current(), status, page, size));
    }

    /** 0, which means "from the start", for a header that is missing or not one of our ids. */
    private static long pieceNumber(String lastEventId) {
        if (lastEventId == null) {
            return 0;
        }
        try {
            return Math.max(0, Long.parseLong(lastEventId.trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
