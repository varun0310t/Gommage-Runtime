package io.gommage.api.mcp;

import io.gommage.api.auth.Caller;
import io.gommage.api.job.JobService;
import io.gommage.api.job.SubmitJobRequest;
import io.gommage.jobstore.Job;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * The MCP library checks each call's arguments against the input schema built from the method's
 * parameters, so a missing argument, or one of the wrong type, never gets this far.
 *
 * <p>All four hints are set on every tool: the library sends its defaults for any left out, and
 * those say "may destroy data" and "reaches the outside world". No tool reaches outside Gommage,
 * since the sandboxes have no network. The hints' title is also the tool's title.
 */
@Component
public class JobTools {

    private final JobService jobService;
    private final ToolResults results;
    private final McpProperties properties;

    public JobTools(JobService jobService, ToolResults results, McpProperties properties) {
        this.jobService = jobService;
        this.results = results;
        this.properties = properties;
    }

    /** The hints: not idempotent, since every call starts a new job, but it changes nothing already there. */
    @McpTool(
            name = "run_code",
            description = """
                    Runs a program once, in a new sandbox, and answers when it has ended: its status, \
                    exitCode, stdout and stderr. status is SUCCEEDED, FAILED (failureReason says why), \
                    TIMED_OUT or CANCELLED. Nothing is kept after the run: to keep files between runs, \
                    use a session (start_session). A run that has not ended in \
                    time comes back with its jobId and status so far: call get_job with the jobId to \
                    get the result.""",
            annotations = @McpAnnotations(
                    title = "Run code",
                    readOnlyHint = false,
                    destructiveHint = false,
                    idempotentHint = false,
                    openWorldHint = false))
    public CallToolResult runCode(
            @McpToolParam(description = "The language of the code, such as python") String language,
            @McpToolParam(description = "The program to run, as source code") String code,
            @McpToolParam(required = false, description = "Text for the program to read from its standard input")
                    String stdin,
            @McpToolParam(required = false, description = "How many seconds the program may run. "
                    + "The server default if left out")
                    Integer timeoutSec,
            @McpToolParam(required = false, description = "How many MB of memory the program may use. "
                    + "The server default if left out")
                    Integer memoryMb,
            @McpToolParam(required = false, description = "How much CPU the program may use, in thousandths "
                    + "of a core: 500 is half a core. The server default if left out")
                    Integer cpuMillicores) {
        SubmitJobRequest request = new SubmitJobRequest(
                language, code, stdin, new SubmitJobRequest.Limits(cpuMillicores, memoryMb, timeoutSec));
        return results.answer(() -> {
            Caller caller = Caller.current();
            Job job = jobService.submit(caller, results.validated(request));
            return JobResult.of(waitForEnd(caller, job));
        });
    }

    @McpTool(
            name = "get_job",
            description = """
                    The status of a run that run_code started, and its result once it has ended. For a \
                    run that had not ended yet when run_code answered.""",
            annotations = @McpAnnotations(
                    title = "Get a job",
                    readOnlyHint = true,
                    destructiveHint = false,
                    idempotentHint = true,
                    openWorldHint = false))
    public CallToolResult getJob(@McpToolParam(description = "The jobId that run_code answered with") String jobId) {
        return results.answer(
                () -> JobResult.of(jobService.get(Caller.current(), ToolResults.uuid("jobId", jobId))));
    }

    /**
     * Returns the job as last read, ended or not, once gommage.mcp.max-wait has passed. Holding the
     * HTTP request open meanwhile costs little: a sleeping virtual thread holds no OS thread.
     */
    private Job waitForEnd(Caller caller, Job job) {
        long deadline = System.nanoTime() + properties.maxWait().toNanos();
        while (!job.getStatus().isFinal() && System.nanoTime() - deadline < 0) {
            try {
                Thread.sleep(properties.pollEvery());
            } catch (InterruptedException e) {
                // The API is shutting down. The agent still gets the job's id, for get_job.
                Thread.currentThread().interrupt();
                break;
            }
            job = jobService.get(caller, job.getId());
        }
        return job;
    }
}
