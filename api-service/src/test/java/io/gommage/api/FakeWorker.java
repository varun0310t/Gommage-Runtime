package io.gommage.api;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A worker's internal port, faked with the JDK's HTTP server, for the tests of sessions. Records
 * every request. Answers a start with a container id, a delete with 204, and an exec with a
 * SUCCEEDED result, unless the test sets another answer.
 *
 * <p>A test registers it in the workers table under its {@link #url()}, the way a real worker
 * registers, and the API then places sessions on it. Running real sessions is covered by the
 * worker's own tests.
 */
public final class FakeWorker implements AutoCloseable {

    /** The container id a start is answered with. */
    public static final String CONTAINER = "fake-container";

    private static final String SUCCEEDED = """
            {"status": "SUCCEEDED", "failureReason": null, "exitCode": 0, "stdout": "", "stderr": "",
             "outputTruncated": false, "durationMs": 5}""";

    private final HttpServer server;
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private boolean stopped;

    /** What a start is answered with. A test may set another answer. */
    public volatile Answer startAnswer = new Answer(201, "{\"containerId\": \"" + CONTAINER + "\"}");

    /** What an exec is answered with. A test may set another answer. */
    public volatile Answer execAnswer = new Answer(200, SUCCEEDED);

    public FakeWorker() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", this::answer);
        server.setExecutor(threads);
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Every request so far, oldest first. */
    public List<Received> received() {
        return received;
    }

    private void answer(HttpExchange exchange) throws IOException {
        try {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            received.add(new Received(
                    method, path, new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            Answer answer = switch (method) {
                case "DELETE" -> new Answer(204, null);
                case "POST" -> path.endsWith("/exec") ? execAnswer : startAnswer;
                default -> new Answer(405, null);
            };
            if (answer.body() == null) {
                exchange.sendResponseHeaders(answer.status(), -1);
                return;
            }
            byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders()
                    .set("Content-Type", answer.status() < 300 ? "application/json" : "application/problem+json");
            exchange.sendResponseHeaders(answer.status(), body.length);
            exchange.getResponseBody().write(body);
        } finally {
            exchange.close();
        }
    }

    /** Stops answering. A worker that cannot be reached, from then on. */
    @Override
    public synchronized void close() {
        if (!stopped) {
            stopped = true;
            server.stop(0);
            threads.close();
        }
    }

    /** One request the fake worker was sent. */
    public record Received(String method, String path, String body) {
    }

    /** What the fake worker answers with. A null body is an empty answer. */
    public record Answer(int status, String body) {
    }
}
