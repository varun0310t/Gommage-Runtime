package io.gommage.api.mcp;

import io.gommage.api.job.JobService;
import io.gommage.api.job.SubmitJobRequest;
import io.gommage.jobstore.Job;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * The tools for one-off runs. run_code does what POST /api/v1/jobs does and then waits for the job
 * to end. get_job does what GET /api/v1/jobs/{id} does. Both go through JobService, as the REST API
 * does.
 *
 * <p>The Spring AI starter finds the methods marked @McpTool and offers them at /mcp. It builds each
 * tool's input schema from the method's parameters, leaving out of "required" the ones marked
 * required = false. The MCP library checks every call's arguments against that schema before it
 * calls the method, so a missing argument, or one of the wrong type, never gets this far.
 *
 * <p>Each tool says how it touches the world, as hints for the agent's client. All four hints are set
 * on every tool, because the library sends its defaults for any left out, and those say "may
 * destroy data" and "reaches the outside world". No tool here reaches anything outside Gommage,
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

    /**
     * The hints: every call starts a new job, so the tool is not idempotent. But it changes nothing
     * that is there already, so it is not destructive.
     */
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
            Job job = jobService.submit(results.validated(request));
            return JobResult.of(waitForEnd(job));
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
        return results.answer(() -> JobResult.of(jobService.get(ToolResults.uuid("jobId", jobId))));
    }

    /**
     * Reads the job again every gommage.mcp.poll-every until it has ended or gommage.mcp.max-wait
     * has passed, and returns it as last read. The tool call holds its HTTP request open meanwhile.
     * That costs little, because the API serves each request on a virtual thread, and a sleeping
     * virtual thread holds no OS thread.
     */
    private Job waitForEnd(Job job) {
        long deadline = System.nanoTime() + properties.maxWait().toNanos();
        while (!job.getStatus().isFinal() && System.nanoTime() - deadline < 0) {
            try {
                Thread.sleep(properties.pollEvery());
            } catch (InterruptedException e) {
                // The API is shutting down. The agent still gets the job's id, for get_job.
                Thread.currentThread().interrupt();
                break;
            }
            job = jobService.get(job.getId());
        }
        return job;
    }
}
