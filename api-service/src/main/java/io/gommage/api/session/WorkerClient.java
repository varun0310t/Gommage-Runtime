package io.gommage.api.session;

import io.gommage.common.session.ExecRequest;
import io.gommage.common.session.ExecResult;
import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.StartSessionRequest;
import io.gommage.common.session.StartSessionResponse;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Calls a worker's internal port, the /internal/sessions endpoints, with the request and answer
 * records from common. Every failure, an error answer or no answer, is a
 * {@link WorkerCallException}.
 *
 * <p>Connecting gives up after 2 s, so a worker that is down is noticed quickly. Start and delete
 * may take 30 s to answer. An exec may take much longer, because it first waits for the execs
 * ahead of it in the session: see {@link #execAnswerTimeout}.
 */
@Component
public class WorkerClient implements AutoCloseable {

    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    static final Duration START_AND_DELETE_TIMEOUT = Duration.ofSeconds(30);

    /** Per exec, on top of its time limit: writing its files, starting it, collecting its output. */
    private static final int EXEC_OVERHEAD_SEC = 5;

    /** For the call as a whole, on top of the execs. */
    private static final Duration CALL_MARGIN = Duration.ofSeconds(10);

    private final JsonMapper json;
    private final HttpClient http;
    private final RestClient shortCalls;
    private final RestClient execCalls;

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

    @Override
    public void close() {
        http.close();
    }

    private <T> T call(Supplier<T> call) {
        try {
            return call.get();
        } catch (RestClientResponseException e) {
            Problem problem = problemIn(e);
            throw new WorkerCallException(e.getStatusCode().value(), problem.detail(), problem.endReason(), e);
        } catch (RestClientException e) {
            throw new WorkerCallException(0, null, null, e);
        }
    }

    /** The parts of the worker's problem answer that matter here. Empty if it was not one. */
    private Problem problemIn(RestClientResponseException e) {
        try {
            Problem problem = json.readValue(e.getResponseBodyAsString(), Problem.class);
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

    record Problem(String detail, SessionEndReason endReason) {

        static final Problem NONE = new Problem(null, null);
    }
}
