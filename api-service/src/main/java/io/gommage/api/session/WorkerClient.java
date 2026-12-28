package io.gommage.api.session;

import io.gommage.common.session.ExecRequest;
import io.gommage.common.session.ExecResult;
import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.StartSessionRequest;
import io.gommage.common.session.StartSessionResponse;
import io.gommage.common.session.WorkspaceFile;
import io.gommage.common.session.WorkspaceListing;
import io.gommage.common.session.WorkspacePaths;
import io.gommage.jobstore.WorkerAccess;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Every failure, an error answer or no answer, is a {@link WorkerCallException}. Connecting gives
 * up after 2 s, so a worker that is down is noticed quickly.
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
        // HTTP/1.1: the internal port is plain HTTP, so asking to upgrade to HTTP/2 is wasted.
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
        this.shortCalls = restClient(START_AND_DELETE_TIMEOUT);
        this.execCalls = restClient(execAnswerTimeout(properties));
        this.fileCalls = restClient(FILE_TIMEOUT);
    }

    /**
     * Long enough for a full line: the exec and every exec that may wait ahead of it, each running
     * to its longest time limit. 335 s with 4 waiting execs and a 60 s limit.
     */
    static Duration execAnswerTimeout(SessionProperties properties) {
        long perExec = properties.execTimeout().maxSec() + EXEC_OVERHEAD_SEC;
        return Duration.ofSeconds((properties.maxWaitingExecs() + 1) * perExec).plus(CALL_MARGIN);
    }

    StartSessionResponse start(WorkerAccess worker, StartSessionRequest request) {
        return call(() -> shortCalls.post()
                .uri(worker.getBaseUrl() + "/internal/sessions")
                .headers(with(worker))
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(StartSessionResponse.class));
    }

    ExecResult exec(WorkerAccess worker, UUID sessionId, ExecRequest request) {
        return call(() -> execCalls.post()
                .uri(worker.getBaseUrl() + "/internal/sessions/{id}/exec", sessionId)
                .headers(with(worker))
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(ExecResult.class));
    }

    /** The worker answers 204 even if it has no such container. */
    void delete(WorkerAccess worker, UUID sessionId) {
        call(() -> shortCalls.delete()
                .uri(worker.getBaseUrl() + "/internal/sessions/{id}", sessionId)
                .headers(with(worker))
                .retrieve()
                .toBodilessEntity());
    }

    WorkspaceListing listFiles(WorkerAccess worker, UUID sessionId) {
        return call(() -> fileCalls.get()
                .uri(worker.getBaseUrl() + "/internal/sessions/{id}/files", sessionId)
                .headers(with(worker))
                .retrieve()
                .body(WorkspaceListing.class));
    }

    /** A receiver that stops reading early ends the connection, and the rest of the file is not sent. */
    <T> T download(WorkerAccess worker, UUID sessionId, String path, FileReceiver<T> receiver) {
        return call(() -> fileCalls.get()
                .uri(fileUri(worker, sessionId, path))
                .headers(with(worker))
                .exchange((request, response) -> {
                    if (response.getStatusCode().isError()) {
                        String body = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
                        throw failed(response.getStatusCode().value(), body, null);
                    }
                    return receiver.receive(response.getHeaders().getContentLength(), response.getBody());
                }));
    }

    /** @param size -1 if not known */
    WorkspaceFile upload(WorkerAccess worker, UUID sessionId, String path, long size, InputStream content) {
        return call(() -> {
            RestClient.RequestBodySpec request = fileCalls.put()
                    .uri(fileUri(worker, sessionId, path))
                    .headers(with(worker))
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

    private static Consumer<HttpHeaders> with(WorkerAccess worker) {
        return headers -> headers.setBearerAuth(worker.getAccessKey());
    }

    private static URI fileUri(WorkerAccess worker, UUID sessionId, String path) {
        return URI.create(
                worker.getBaseUrl() + "/internal/sessions/" + sessionId + "/files/" + WorkspacePaths.inUrl(path));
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

    /** Empty if the body was not a problem answer. */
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
