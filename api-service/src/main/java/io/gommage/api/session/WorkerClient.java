package io.gommage.api.session;

import io.gommage.common.session.ExecRequest;
import io.gommage.common.session.ExecResult;
import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.StartSessionRequest;
import io.gommage.common.session.StartSessionResponse;
import io.gommage.common.session.WorkspaceFile;
import io.gommage.common.session.WorkspaceListing;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.json.JsonMapper;

/**
 * Calls a worker's internal port, the /internal/sessions endpoints, with the request and answer
 * records from common. Every failure, an error answer or no answer, is a
 * {@link WorkerCallException}.
 *
 * <p>Connecting gives up after 2 s, so a worker that is down is noticed quickly. Start and delete
 * may take 30 s to answer, and a file 3 minutes. An exec may take much longer, because it first
 * waits for the execs ahead of it in the session: see {@link #execAnswerTimeout}.
 */
@Component
public class WorkerClient implements AutoCloseable {

    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    static final Duration START_AND_DELETE_TIMEOUT = Duration.ofSeconds(30);

    /** Longer than the 2 minutes a worker gives one read or write of a file. */
    static final Duration FILE_TIMEOUT = Duration.ofMinutes(3);

    /** Per exec, on top of its time limit: writing its files, starting it, collecting its output. */
    private static final int EXEC_OVERHEAD_SEC = 5;

    /** For the call as a whole, on top of the execs. */
    private static final Duration CALL_MARGIN = Duration.ofSeconds(10);

    private final JsonMapper json;
    private final HttpClient http;
    private final RestClient shortCalls;
    private final RestClient execCalls;
    private final RestClient fileCalls;

    public WorkerClient(SessionProperties properties, JsonMapper json) {
        this.json = json;
        // HTTP/1.1: the internal port is plain HTTP, and asking to upgrade to HTTP/2 only adds a
        // round of headers for nothing.
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
        this.shortCalls = restClient(START_AND_DELETE_TIMEOUT);
        this.execCalls = restClient(execAnswerTimeout(properties));
        this.fileCalls = restClient(FILE_TIMEOUT);
    }

    /**
     * How long an exec may take to answer: long enough for a full line, the exec itself and every
     * exec that may wait ahead of it, each running to its longest time limit. 335 s with 4 waiting
     * execs and a 60 s limit.
     */
    static Duration execAnswerTimeout(SessionProperties properties) {
        long perExec = properties.execTimeout().maxSec() + EXEC_OVERHEAD_SEC;
        return Duration.ofSeconds((properties.maxWaitingExecs() + 1) * perExec).plus(CALL_MARGIN);
    }

    /** Asks the worker to start the session's container. */
    StartSessionResponse start(String workerUrl, StartSessionRequest request) {
        return call(() -> shortCalls.post()
                .uri(workerUrl + "/internal/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(StartSessionResponse.class));
    }

    /** Runs one exec in the session and returns its result once it has ended. */
    ExecResult exec(String workerUrl, UUID sessionId, ExecRequest request) {
        return call(() -> execCalls.post()
                .uri(workerUrl + "/internal/sessions/{id}/exec", sessionId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(ExecResult.class));
    }

    /** Asks the worker to remove the session's container. The worker answers 204 even if it has none. */
    void delete(String workerUrl, UUID sessionId) {
        call(() -> shortCalls.delete()
                .uri(workerUrl + "/internal/sessions/{id}", sessionId)
                .retrieve()
                .toBodilessEntity());
    }

    WorkspaceListing listFiles(String workerUrl, UUID sessionId) {
        return call(() -> fileCalls.get()
                .uri(workerUrl + "/internal/sessions/{id}/files", sessionId)
                .retrieve()
                .body(WorkspaceListing.class));
    }

    /** Downloads one file and hands it to the receiver while the answer is still open. */
    void download(String workerUrl, UUID sessionId, String path, FileReceiver receiver) {
        call(() -> fileCalls.get()
                .uri(fileUri(workerUrl, sessionId, path))
                .exchange((request, response) -> {
                    if (response.getStatusCode().isError()) {
                        String body = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
                        throw failed(response.getStatusCode().value(), body, null);
                    }
                    receiver.receive(response.getHeaders().getContentLength(), response.getBody());
                    return null;
                }));
    }

    /**
     * Uploads one file, passing the content on as it is read.
     *
     * @param size the content's length, or -1 if it is not known
     */
    WorkspaceFile upload(String workerUrl, UUID sessionId, String path, long size, InputStream content) {
        return call(() -> {
            RestClient.RequestBodySpec request = fileCalls.put()
                    .uri(fileUri(workerUrl, sessionId, path))
                    .contentType(MediaType.APPLICATION_OCTET_STREAM);
            if (size >= 0) {
                request.contentLength(size);
            }
            return request.body(out -> content.transferTo(out)).retrieve().body(WorkspaceFile.class);
        });
    }

    @Override
    public void close() {
        http.close();
    }

    /** Each segment of the path is encoded on its own, so its slashes stay slashes. */
    private static URI fileUri(String workerUrl, UUID sessionId, String path) {
        String encoded = Arrays.stream(path.split("/"))
                .map(segment -> UriUtils.encodePathSegment(segment, StandardCharsets.UTF_8))
                .collect(Collectors.joining("/"));
        return URI.create(workerUrl + "/internal/sessions/" + sessionId + "/files/" + encoded);
    }

    private <T> T call(Supplier<T> call) {
        try {
            return call.get();
        } catch (RestClientResponseException e) {
            throw failed(e.getStatusCode().value(), e.getResponseBodyAsString(), e);
        } catch (RestClientException e) {
            throw new WorkerCallException(0, null, null, null, e);
        }
    }

    private WorkerCallException failed(int status, String body, Throwable cause) {
        Problem problem = problemIn(body);
        return new WorkerCallException(status, problem.detail(), problem.endReason(), problem.path(), cause);
    }

    /** The parts of the worker's problem answer that matter here. Empty if it was not one. */
    private Problem problemIn(String body) {
        try {
            Problem problem = json.readValue(body, Problem.class);
            return problem == null ? Problem.NONE : problem;
        } catch (RuntimeException notAProblem) {
            return Problem.NONE;
        }
    }

    private RestClient restClient(Duration answerTimeout) {
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(http);
        requests.setReadTimeout(answerTimeout);
        return RestClient.builder()
                .requestFactory(requests)
                // The application's mapper, so records are read and written as they are elsewhere.
                .configureMessageConverters(
                        converters -> converters.registerDefaults().withJsonConverter(new JacksonJsonHttpMessageConverter(json)))
                .build();
    }

    record Problem(String detail, SessionEndReason endReason, String path) {

        static final Problem NONE = new Problem(null, null, null);
    }
}
