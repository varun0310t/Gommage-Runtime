package io.gommage.api.website;

import io.gommage.api.job.JobService;
import io.gommage.api.session.SessionListResponse;
import io.gommage.api.session.SessionService;
import io.gommage.jobstore.ListedJob;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** What the account's agents have done and are doing. */
@RestController
@RequestMapping("/website")
class WorkController {

    private static final int ROWS = 20;
    private static final int LAST_PAGE = 1_000_000;

    private final SessionService sessions;
    private final JobService jobs;

    WorkController(SessionService sessions, JobService jobs) {
        this.sessions = sessions;
        this.jobs = jobs;
    }

    record JobRows(List<JobRow> jobs, int page, int totalPages) {
    }

    /** Those that have not ended come first. */
    @GetMapping("/sessions")
    SessionListResponse sessions(@RequestParam(defaultValue = "0") @Min(0) @Max(LAST_PAGE) int page) {
        return SessionListResponse.from(sessions.listRunningFirst(Visitor.current().asCaller(), page, ROWS));
    }

    @GetMapping("/jobs")
    JobRows jobs(@RequestParam(defaultValue = "0") @Min(0) @Max(LAST_PAGE) int page) {
        Page<ListedJob> found = jobs.list(Visitor.current().asCaller(), null, page, ROWS);
        return new JobRows(found.map(JobRow::of).getContent(), page, found.getTotalPages());
    }

    @GetMapping("/jobs/{id}")
    JobDetails job(@PathVariable UUID id) {
        return JobDetails.of(jobs.get(Visitor.current().asCaller(), id));
    }
}
